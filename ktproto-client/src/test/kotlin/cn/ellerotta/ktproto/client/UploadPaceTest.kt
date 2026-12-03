package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * uploads over a tester's phone vpn on mobile data (`.qa/tester-1201/PLAN.md`): every write is taken at once and the bytes
 * of all connections leave through one queue at 10–14 kb/s ([LatencyProxy.oneUplink]), which sometimes carries nothing
 * for half a minute. every session of dc 2, the main one too, goes through it
 */
class UploadPaceTest {
    private fun test(block: suspend CoroutineScope.(FakeCluster, TelegramClient, LatencyProxy) -> Unit) = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            LatencyProxy(dc.port, ONE_WAY_MILLIS).use { proxy ->
                proxy.oneUplink = true
                // help.getConfig names the proxy, so the upload sessions go through it too
                dc.dcOptions = listOf(DcOption(id = 2, ipAddress = "127.0.0.1", port = proxy.port))
                withTimeout(180_000) {
                    val client = TelegramClient(
                        ClientConfig(
                            apiId = 12345,
                            apiHash = "hash",
                            testMode = true,
                            dcs = cluster.servers.map { if (it.dcId == 2) DcAddress(2, "127.0.0.1", proxy.port, test = true) else it.address },
                            serverKeys = listOf(FakeServerKey.shared.publicKey),
                            session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                        ),
                    )
                    client.connect()
                    val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
                    client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                    block(cluster, client, proxy)
                    client.close()
                }
            }
        }
    }

    /**
     * a call of the main session every [everyMillis], each one's time from call to answer in [millis] and the bytes that went
     * up meanwhile in [upBytes]
     */
    private fun CoroutineScope.mainCalls(
        client: TelegramClient,
        proxy: LatencyProxy,
        millis: MutableList<Long>,
        upBytes: MutableList<Long>,
        everyMillis: Long = 2_000,
    ) = launch {
        while (true) {
            delay(everyMillis)
            val started = System.nanoTime()
            val up = proxy.upBytes
            client.invoke(GetConfig)
            upBytes += proxy.upBytes - up
            millis += (System.nanoTime() - started) / 1_000_000
        }
    }

    @Test
    fun aTwelveKilobyteUplinkTakesAPhotoUpWhileTheMainSessionKeepsAnswering() = test { cluster, client, proxy ->
        // 19:48:52: two 128 kb parts went at once into the vpn, a read waited 40.8 s behind them, both connections were
        // taken for dead after 15 s and every part went up to four times
        proxy.upBytesPerSecond = UPLINK
        val bytes = Random(1).nextBytes(PHOTO)
        val answers = CopyOnWriteArrayList<Long>()
        val upMeanwhile = CopyOnWriteArrayList<Long>()
        val calls = mainCalls(client, proxy, answers, upMeanwhile)
        val started = System.nanoTime()
        val events = withTimeoutOrNull(90_000) { client.uploadFile("photo.jpg", UploadSource.of(bytes)).toList() }
        val millis = (System.nanoTime() - started) / 1_000_000
        calls.cancelAndJoin()
        println("upload pace: ${PHOTO / 1024} kb at ${UPLINK / 1000} kb/s in $millis ms, ${proxy.upBytes / 1024} kb up, main calls answered in $answers ms, $upMeanwhile bytes up meanwhile")
        assertNotNull(events, "the upload did not end in 90 s: ${cluster.uploadPartCalls}, main calls $answers")
        val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // small parts, each once, one at a time: two seconds of 12 kb/s are 24 kb, less than two parts
        assertEquals(setOf(SLOW_UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
        val calledParts = cluster.uploadPartCalls.filterKeys { it.first == file.id }
        assertTrue(calledParts.values.all { it == 1 }, calledParts.toString())
        val inFlight = events.filterIsInstance<Upload.Progress>().map { it.inFlight }
        assertTrue(inFlight.all { it == 0 }, "other parts in flight: $inFlight")
        // a call of the main session waits behind one part at most: no part goes while it waits, so what goes up meanwhile
        // is the rest of the part already out and a few kb of calls and acks
        assertTrue(answers.size >= 5 && upMeanwhile.all { it < SLOW_UPLOAD_PART_SIZE + 8 * 1024 }, "main calls answered in $answers ms with $upMeanwhile bytes up meanwhile")
    }

    @Test
    fun aStallInTheMiddleLeavesOnePartWaitingAndTheMainSessionFirstAfterIt() = test { cluster, client, proxy ->
        // 19:50:01–19:50:37: nothing went up for 36 s, then everything at once
        proxy.upBytesPerSecond = UPLINK
        val bytes = Random(2).nextBytes(PHOTO)
        val started = System.nanoTime()
        // a third of the photo up, the stall comes with the next part on its way
        val midway = CompletableDeferred<Unit>()
        val upload = async {
            withTimeoutOrNull(150_000) {
                client.uploadFile("photo.jpg", UploadSource.of(bytes))
                    .onEach { if (it is Upload.Progress && it.uploaded >= STALL_AFTER_BYTES) midway.complete(Unit) }
                    .toList()
            }
        }
        midway.await()
        proxy.upStalled = true
        delay(STALL_MILLIS / 2)
        // a read of the user's during the stall: when it is answered, and the bytes that went up by then
        val read = async {
            client.invoke(GetConfig)
            System.nanoTime() to proxy.upBytes
        }
        delay(STALL_MILLIS / 2)
        proxy.upStalled = false
        val stallEnded = System.nanoTime()
        val upAtStallEnd = proxy.upBytes
        val (readAt, upAtRead) = read.await()
        val readAfterStall = (readAt - stallEnded) / 1_000_000
        val upBeforeRead = upAtRead - upAtStallEnd
        val events = upload.await()
        val millis = (System.nanoTime() - started) / 1_000_000
        println("upload pace: ${PHOTO / 1024} kb at ${UPLINK / 1000} kb/s with a ${STALL_MILLIS / 1000} s stall in $millis ms, ${proxy.upBytes / 1024} kb up, the read answered $readAfterStall ms and $upBeforeRead bytes after the stall, parts ${cluster.uploadPartCalls}")
        assertNotNull(events, "the upload did not end in 150 s: ${cluster.uploadPartCalls}")
        val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // no pile of parts behind the stall: a few small parts in the tunnel at most, and whatever the session sends again
        assertTrue(proxy.upBytes < PHOTO + 6L * SLOW_UPLOAD_PART_SIZE, "${proxy.upBytes} bytes went up for $PHOTO")
        // the read goes first after the part waiting in the stall: less than the 8 s at 12 kb/s it was allowed went up before it
        assertTrue(upBeforeRead < 3L * SLOW_UPLOAD_PART_SIZE, "$upBeforeRead bytes went up after the stall before the read was answered")
    }

    @Test
    fun thePaceComesBackUpOnceTheUplinkCarriesAgain() = test { cluster, client, proxy ->
        // a speed test of the tester's showed 0 mbit/s up at one moment: the uplink knows it is slow after a photo, then
        // carries everything again and the next file goes as fast as a fast uplink allows
        proxy.upBytesPerSecond = UPLINK
        client.uploadFile("small.jpg", UploadSource.of(Random(3).nextBytes(48 * 1024))).toList()
        proxy.upBytesPerSecond = 0
        val bytes = Random(4).nextBytes(4 * 1024 * 1024)
        val started = System.nanoTime()
        val events = client.uploadFile("big.bin", UploadSource.of(bytes)).toList()
        val millis = (System.nanoTime() - started) / 1_000_000
        val inFlight = events.filterIsInstance<Upload.Progress>().maxOf { it.inFlight }
        println("upload pace: 4 mb after a slow photo in $millis ms, at most $inFlight parts in flight")
        val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // the parts in flight grow each round trip as long as a part is answered within 2 s, 20 times the 0.1 s round trip
        assertTrue(inFlight >= 8, "at most $inFlight parts in flight")
    }

    @Test
    fun anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink() = test { cluster, client, proxy ->
        // nothing measured yet: a file over 1 mb starts in 128 kb parts; two of them show the uplink slow
        proxy.upBytesPerSecond = 20_000
        val bytes = Random(5).nextBytes(1_500_000)
        val events = mutableListOf<Upload>()
        withTimeout(90_000) {
            client.uploadFile("video.mp4", UploadSource.of(bytes)).collect { event ->
                events += event
                // once it started over the uplink carries everything again, so the test is quick
                if (event is Upload.Progress && event.part == -1) proxy.upBytesPerSecond = 0
            }
        }
        val progress = events.filterIsInstance<Upload.Progress>()
        val first = progress.first().fileId
        assertEquals(UPLOAD_PART_SIZE, progress.first().partSize)
        val over = progress.single { it.part == -1 }
        assertEquals(0, over.uploaded)
        assertEquals(SLOW_UPLOAD_PART_SIZE, over.partSize)
        assertTrue(over.fileId != first)
        assertTrue(progress.takeWhile { it !== over }.size in 2..3, progress.map { it.uploaded }.toString())
        val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
        assertEquals(over.fileId, file.id)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertEquals(setOf(SLOW_UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
    }

    @Test
    fun theUplinkKeepsOneSmallPartOutWhileSlowAndHoldsPartsForTheMainSession() = runBlocking {
        var now = 0L
        val uplink = Uplink { now }
        assertEquals(SLOW_UPLOAD_PART_SIZE, uplink.partSize(PHOTO.toLong()))
        assertEquals(UPLOAD_PART_SIZE, uplink.partSize(5L * 1024 * 1024))
        // a part of 32 kb answered after 2.7 s: 12 kb/s
        val first = uplink.enter(SLOW_UPLOAD_PART_SIZE) { false }
        now += 2_700_000_000L
        first.answered()
        first.leave()
        assertTrue(uplink.slow())
        assertEquals(SLOW_UPLOAD_PART_SIZE, uplink.partSize(5L * 1024 * 1024))
        val second = uplink.enter(SLOW_UPLOAD_PART_SIZE) { false }
        assertNull(withTimeoutOrNull(300) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } }, "a second part went out at 12 kb/s")
        second.leave()
        // a call of the main session waits: no part goes until it is answered, at most 10 s of it
        val call = uplink.mainCallStarted()
        assertNull(withTimeoutOrNull(300) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } }, "a part went out while a main call waited")
        val held = async { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } }
        delay(100)
        uplink.mainCallEnded(call)
        // the end of the call lets it go, at the latest at the uplink's next look a second later
        withTimeout(10_000) { held.await() }.leave()
        uplink.mainCallStarted()
        now += 10_000_000_000L
        withTimeout(500) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } }.leave()
    }

    @Test
    fun aPartAnsweredQuicklyAfterAStallTakesThePaceBackUp() = runBlocking {
        var now = 0L
        val uplink = Uplink { now }
        // a part held 40 s by a stall: about 800 bytes/s
        val stalled = uplink.enter(SLOW_UPLOAD_PART_SIZE) { false }
        now += 40_000_000_000L
        stalled.answered()
        stalled.leave()
        assertTrue(uplink.slow())
        // the next one answered in 100 ms: 320 kb/s, 640 kb in flight
        val quick = uplink.enter(SLOW_UPLOAD_PART_SIZE) { false }
        now += 100_000_000L
        quick.answered()
        quick.leave()
        assertTrue(!uplink.slow())
        val parts = List(20) { withTimeout(500) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } } }
        assertNull(withTimeoutOrNull(300) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { false } }, "more than 640 kb in flight")
        // while a session gets no answer, one part at a time
        parts.forEach { it.leave() }
        val alone = uplink.enter(SLOW_UPLOAD_PART_SIZE) { true }
        assertNull(withTimeoutOrNull(300) { uplink.enter(SLOW_UPLOAD_PART_SIZE) { true } }, "a second part went out while struggling")
        alone.leave()
    }

    private companion object {
        const val ONE_WAY_MILLIS = 50L
        const val UPLINK = 12_000L
        const val PHOTO = 234 * 1024
        const val STALL_AFTER_BYTES = 3L * SLOW_UPLOAD_PART_SIZE
        const val STALL_MILLIS = 36_000L
    }
}
