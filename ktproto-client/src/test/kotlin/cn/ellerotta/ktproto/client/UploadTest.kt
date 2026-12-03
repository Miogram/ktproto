package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.InputFileBig
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UploadTest {
    private fun test(
        login: Boolean = true,
        floodWaitThresholdSeconds: Int = 10,
        session: SessionConfig = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        timeoutMillis: Long = 120_000,
        block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit,
    ) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(timeoutMillis) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        session = session,
                        floodWaitThresholdSeconds = floodWaitThresholdSeconds,
                    ),
                )
                client.connect()
                if (login) {
                    val phone = "9996621234"
                    val sent = client.invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
                    client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                }
                block(cluster, client)
                client.close()
            }
        }
    }

    @Test
    fun aSlowUplinkGetsEveryPartThroughWithoutSendingItOverAndOver() = test(
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, answerTimeoutMillis = 4_000),
    ) { cluster, client ->
        // a tester's phone on a lossy mobile uplink: parts of 512 kb went ten at a time in containers of two, each call's
        // answer timed from before its write, so every connection was taken for dead before a part got through and every
        // part went again from its first byte on the next one; nothing arrived in 25 min. here a 128 kb part takes 1.5 s
        // alone, longer than a third of the answer timeout, and two of them 3 s, within it
        val dc = cluster.dc(2)
        LatencyProxy(dc.mediaPort, 20).use { media ->
            media.upBytesPerSecond = 88L * 1024
            dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
            client.connect()
            val bytes = Random(9).nextBytes(768 * 1024)
            val events = withTimeoutOrNull(60_000) { client.uploadFile("video.mp4", UploadSource.of(bytes)).toList() }
            assertNotNull(events, "the upload did not end within a minute, ${media.upBytes} bytes went up: ${cluster.uploadPartCalls}")
            val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
            assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
            // the bubble moves part by part
            val progress = listOf(0L) + events.filterIsInstance<Upload.Progress>().map { it.uploaded }
            assertTrue(progress.zipWithNext { a, b -> b - a }.all { it in 1..128 * 1024 }, progress.toString())
            // no part went more than twice, nor the file as a whole
            val calls = cluster.uploadPartCalls.filterKeys { it.first == file.id }
            assertTrue(calls.values.all { it <= 2 }, calls.toString())
            assertTrue(media.upBytes <= 2L * bytes.size + 64 * 1024, "${media.upBytes} bytes went up for ${bytes.size}")
        }
    }

    @Test
    fun anUplinkStallUnderAnUploadKeepsTheFileSessionsOnTheMediaAddress() = test(
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100, answerTimeoutMillis = 1_000),
    ) { cluster, client ->
        // a tester's phone vpn: 4 mbit/s down and an upload that stopped for half a minute. each upload connection wrote its
        // 128 kb part into the vpn at once, read nothing and was ended for want of an answer; two such in a row took the
        // media address for dead and moved the session onto a key exchange over the same stalled uplink. a connection
        // with a large write still out says nothing about its address. since journal 0224 a file session waits on a
        // connection that worked while its part is out, so the stall may end no connection at all (an upload session opened
        // during it does have its first connections ended): however many end, every file connection stays on the media address
        val dc = cluster.dc(2)
        LatencyProxy(dc.mediaPort, 20).use { media ->
            // everything toward the server through one queue, like the vpn's tunnel, held while stalled
            media.oneUplink = true
            dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
            client.connect()
            // the upload sessions are open and have their keys
            assertIs<Upload.Done>(client.uploadFile("small.jpg", UploadSource.of(Random(10).nextBytes(1000))).last())
            val accepted = dc.connectionsAccepted()
            val mediaBefore = dc.events.count { it == "media connection" }
            val bytes = Random(11).nextBytes(234 * 1024)
            media.upStalled = true
            launch {
                delay(9_000)
                media.upStalled = false
            }
            val events = withTimeoutOrNull(40_000) { client.uploadFile("photo.jpg", UploadSource.of(bytes)).toList() }
            assertNotNull(events, "the upload did not end within 40 s: ${cluster.uploadPartCalls}")
            val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
            assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
            val mediaConnections = dc.events.count { it == "media connection" } - mediaBefore
            assertTrue(mediaConnections >= 1, "the photo went over $mediaConnections media connection(s)")
            assertEquals(mediaConnections, dc.connectionsAccepted() - accepted, "a file session left the media address")
        }
    }

    @Test
    fun aPhotoOverATwelveKilobyteUplinkGetsUpSoonAfterA36SecondStall() = test(session = SessionConfig(fetchFutureSalts = false), timeoutMillis = 240_000) { cluster, client ->
        // a tester's link (journal 0224): a 12 kb/s uplink with a 150 ms one-way delay, and 6 s into a 234 kb photo nothing
        // at all goes through for 36 s, then the held bytes come out in a burst. his photo took 164.6 s
        val dc = cluster.dc(2)
        LatencyProxy(dc.mediaPort, 150).use { media ->
            media.upBytesPerSecond = 12_000
            dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
            client.connect()
            val bytes = Random(36).nextBytes(234 * 1024)
            val started = System.nanoTime()
            val stall = launch {
                delay(6_000)
                media.stall(36_000)
            }
            val events = withTimeoutOrNull(220_000) { client.uploadFile("photo.jpg", UploadSource.of(bytes)).toList() }
            val millis = (System.nanoTime() - started) / 1_000_000
            stall.cancel()
            println("stall recovery: a 234 kb photo over a 12 kb/s uplink with a 36 s stall took $millis ms, ${media.upBytes} bytes went up, ${media.accepted} connections, part calls ${cluster.uploadPartCalls.values}")
            assertNotNull(events, "the photo was not up after $millis ms, ${media.upBytes} bytes went up: ${cluster.uploadPartCalls}")
            val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
            assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
            // the stall and the bytes at 12 kb/s take 56 s, the proxy's wall clock; the way back after the stall took 3 s
            // (journal 0224), 9 s before it and 108 s in the tester's log: 24 s for it are eight times what it takes
            val floor = 36_000 + bytes.size * 1_000L / 12_000
            assertTrue(millis < floor + 24_000, "took $millis ms, ${millis - floor} ms past the stall and the bytes")
        }
    }

    @Test
    fun smallFileWithMd5() = test { cluster, client ->
        val bytes = Random(1).nextBytes(1_300_000)
        val events = client.uploadFile("photo.jpg", UploadSource.of(bytes)).toList()
        val done = assertIs<Upload.Done>(events.last())
        val file = assertIs<InputFile>(done.file)
        assertEquals(10, file.parts)
        assertEquals("photo.jpg", file.name)
        val md5 = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(md5, file.md5Checksum)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        val progress = events.filterIsInstance<Upload.Progress>().map { it.uploaded }
        assertEquals(progress.sorted(), progress)
        assertEquals(bytes.size.toLong(), progress.last())
        // parts went over their own session, not the one chats use
        assertTrue(cluster.dc(2).events.count { it == "new_session_created" } >= 2)
    }

    @Test
    fun bigFileInParallelParts() = test { cluster, client ->
        val bytes = Random(2).nextBytes((BIG_FILE_SIZE + 300_000).toInt())
        val done = client.uploadFile("video.mp4", UploadSource.of(bytes), parallel = 6).last() as Upload.Done
        val file = assertIs<InputFileBig>(done.file)
        assertEquals(83, file.parts)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertEquals(setOf(UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
    }

    @Test
    fun failedPartsAreRetriedAndFilesAreReadInPlace() = test { cluster, client ->
        cluster.failUploadPartsOnce += setOf(0, 2)
        val bytes = Random(3).nextBytes(1_100_000)
        val path = Files.createTempFile("ktproto", ".bin").toFile().apply { writeBytes(bytes) }
        val file = (client.uploadFile("doc.bin", UploadSource.of(path)).last() as Upload.Done).file as InputFile
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertTrue(cluster.failUploadPartsOnce.isEmpty())
        path.delete()
    }

    @Test
    fun uploadsUseTheMediaAddress() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        client.connect()
        assertTrue("media connection" !in dc.events)
        val bytes = Random(4).nextBytes(700_000)
        val file = (client.uploadFile("doc.bin", UploadSource.of(bytes)).last() as Upload.Done).file as InputFile
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // only the upload sessions went to the media address, one connection each
        assertEquals(cluster.uploadSessions.size, dc.events.count { it == "media connection" })
    }

    @Test
    fun partsGrowOnlyToStayWithinThePartLimit() {
        assertEquals(UPLOAD_PART_SIZE, uploadPartSize(1))
        assertEquals(UPLOAD_PART_SIZE, uploadPartSize(MAX_UPLOAD_PARTS.toLong() * UPLOAD_PART_SIZE))
        assertEquals(2 * UPLOAD_PART_SIZE, uploadPartSize(MAX_UPLOAD_PARTS.toLong() * UPLOAD_PART_SIZE + 1))
        assertEquals(MAX_UPLOAD_PART_SIZE, uploadPartSize(MAX_UPLOAD_PARTS.toLong() * MAX_UPLOAD_PART_SIZE))
        // a slow uplink's parts, valid for telegram as well: 32 kb, doubled past 4000 of them
        assertEquals(SLOW_UPLOAD_PART_SIZE, uploadPartSize(1, slow = true))
        assertEquals(2 * SLOW_UPLOAD_PART_SIZE, uploadPartSize(MAX_UPLOAD_PARTS.toLong() * SLOW_UPLOAD_PART_SIZE + 1, slow = true))
        assertEquals(MAX_UPLOAD_PART_SIZE, uploadPartSize(MAX_UPLOAD_PARTS.toLong() * MAX_UPLOAD_PART_SIZE, slow = true))
    }

    @Test
    fun aResumedUploadSendsOnlyThePartsTelegramLacks() = test { cluster, client ->
        // over 1 mb, so in 128 kb parts while the pace of the uplink is not known yet
        val bytes = Random(10).nextBytes(9 * UPLOAD_PART_SIZE + 1_000)
        val first = client.uploadFile("doc.bin", UploadSource.of(bytes)).toList().filterIsInstance<Upload.Progress>()
        val fileId = first.first().fileId
        assertEquals(setOf(fileId), first.map { it.fileId }.toSet())
        assertEquals(setOf(UPLOAD_PART_SIZE), first.map { it.partSize }.toSet())
        assertEquals((0..9).toSet(), first.map { it.part }.toSet())
        // the upload stopped after the first eight parts: only the last two go again, under the same file id
        val events = client.uploadFile("doc.bin", UploadSource.of(bytes), resume = UploadResume(fileId, UPLOAD_PART_SIZE, (0..7).toSet())).toList()
        val file = assertIs<InputFile>(assertIs<Upload.Done>(events.last()).file)
        assertEquals(fileId, file.id)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertEquals(8L * UPLOAD_PART_SIZE, assertIs<Upload.Progress>(events.first()).uploaded)
        assertEquals((0..7).associateWith { 1 } + mapOf(8 to 2, 9 to 2), cluster.uploadPartCalls.filterKeys { it.first == fileId }.mapKeys { it.key.second })
        // a resume of other bytes is no resume
        val other = Random(11).nextBytes(2_000)
        val fresh = client.uploadFile("small.bin", UploadSource.of(other), resume = UploadResume(fileId, UPLOAD_PART_SIZE, setOf(4))).last() as Upload.Done
        assertTrue((fresh.file as InputFile).id != fileId)
    }

    @Test
    fun clusterInvalidFetchesTheConfigAndRedials() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        client.connect()
        val bytes = Random(5).nextBytes(1_500_000)
        client.uploadFile("a.bin", UploadSource.of(bytes)).last()
        val configs = dc.executions.getValue(GetConfig.CONSTRUCTOR_ID)
        // the media address moves to another cluster while the upload session is still open on it
        dc.moveMediaAddress()
        val file = (client.uploadFile("b.bin", UploadSource.of(bytes)).last() as Upload.Done).file as InputFile
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertTrue("cluster invalid" in dc.events)
        assertEquals(configs + 1, dc.executions.getValue(GetConfig.CONSTRUCTOR_ID), "one help.getConfig for all parts")
    }

    @Test
    fun serverTimeoutsArePartFailuresToRetry() = test { cluster, client ->
        // https://core.telegram.org/api/errors#other-error-codes: unlisted codes count as 500
        cluster.uploadPartErrors[1] = ConcurrentLinkedQueue(List(2) { FakeAnswer.Error(-503, "Timeout") })
        val bytes = Random(5).nextBytes(700_000)
        val file = (client.uploadFile("doc.bin", UploadSource.of(bytes)).last() as Upload.Done).file as InputFile
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertTrue(cluster.uploadPartErrors.getValue(1).isEmpty())
    }

    @Test
    fun premiumFloodWaitsOfPartsAreWaitedOut() = test(floodWaitThresholdSeconds = 0) { cluster, client ->
        // https://core.telegram.org/api/files: the part must be repeated after X seconds, whatever the threshold
        cluster.uploadPartErrors[0] = ConcurrentLinkedQueue(List(4) { FakeAnswer.Error(420, "FLOOD_PREMIUM_WAIT_1") })
        val events = ConcurrentLinkedQueue<ClientEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { client.events.collect { events += it } }
        val bytes = Random(6).nextBytes(700_000)
        val started = System.nanoTime()
        val file = (client.uploadFile("doc.bin", UploadSource.of(bytes)).last() as Upload.Done).file as InputFile
        assertTrue(System.nanoTime() - started >= 4_000_000_000L, "each wait was waited out")
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        collector.cancel()
        // one upsell per upload, not one per wait
        assertEquals(listOf(ClientEvent.PremiumSpeedLimited(upload = true, seconds = 1)), events.filterIsInstance<ClientEvent.PremiumSpeedLimited>())
    }

    @Test
    fun floodWaitZeroWaitsASecond() = test { cluster, client ->
        cluster.uploadPartErrors[0] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(420, "FLOOD_WAIT_0")))
        val bytes = Random(7).nextBytes(700_000)
        val started = System.nanoTime()
        val file = (client.uploadFile("doc.bin", UploadSource.of(bytes)).last() as Upload.Done).file as InputFile
        assertTrue(System.nanoTime() - started >= 1_000_000_000L, "not retried at once")
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
    }

    @Test
    fun clientErrorsOfPartsAreNotRetried() = test { cluster, client ->
        cluster.uploadPartErrors[0] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(406, "FILE_PART_TOO_SMALL"), FakeAnswer.Error(406, "FILE_PART_TOO_SMALL")))
        val error = assertFailsWith<RpcException> { client.uploadFile("doc.bin", UploadSource.of(Random(8).nextBytes(700_000))).toList() }
        assertEquals(406, error.code)
        assertEquals(1, cluster.uploadPartErrors.getValue(0).size)
    }

    @Test
    fun invalidUploads() = test(login = false) { _, client ->
        assertFailsWith<IllegalArgumentException> { client.uploadFile("empty", UploadSource.of(ByteArray(0))).toList() }
        val error = assertFailsWith<RpcException> { client.uploadFile("x", UploadSource.of(ByteArray(10))).toList() }
        assertEquals("AUTH_KEY_UNREGISTERED", error.errorMessage)
        val huge = object : UploadSource {
            override val size: Long = MAX_UPLOAD_PARTS.toLong() * MAX_UPLOAD_PART_SIZE + 1
            override suspend fun read(offset: Long, length: Int): ByteArray = ByteArray(length)
        }
        assertFailsWith<IllegalArgumentException> { client.uploadFile("huge", huge).toList() }
    }

    @Test
    fun anUnthrottledUploadSpreadsItsPartsOverEightSessionsInValidSizes() = test { cluster, client ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val bytes = Random(8).nextBytes((BIG_FILE_SIZE + 300_000).toInt())
        // the caller's parallel does not hold an unthrottled upload back
        val done = client.uploadFile("video.mp4", UploadSource.of(bytes), parallel = 1).last() as Upload.Done
        val file = assertIs<InputFileBig>(done.file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // the part size is the largest telegram takes, 512 kb, only the last one shorter
        assertEquals(setOf(MAX_UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
        assertEquals(UNTHROTTLED_FILE_SESSIONS, cluster.uploadSessions.size)
    }
}
