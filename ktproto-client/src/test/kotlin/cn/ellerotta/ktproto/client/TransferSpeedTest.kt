package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputFileBig
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Arrays
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * how fast a 50 mb file goes down and up over a network where a part takes half a second from
 * request to answer ([LatencyProxy], 250 ms each way), as the parts of the owner's downloads did
 * (median 532 ms per 512 kb part). the loopback behind the proxy has no bandwidth limit, so the
 * time is the bytes in flight over the round trip: what the parts in flight and their size allow.
 * and how fast files go down together over a slow downlink, where the pong of a call waits behind the parts on its way
 */
class TransferSpeedTest {
    private val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")

    private fun test(
        fileSize: Int = 1024,
        oneWayMillis: Long = ONE_WAY_MILLIS,
        log: MutableList<String>? = null,
        block: suspend CoroutineScope.(FakeCluster, TelegramClient, List<LatencyProxy>) -> Unit,
    ) = runBlocking {
        FakeCluster(fileSize = fileSize).use { cluster ->
            val proxies = cluster.servers.map { LatencyProxy(it.port, oneWayMillis) }
            // help.getConfig names the proxies, so the download and upload sessions go through them too
            cluster.servers.zip(proxies).forEach { (server, proxy) -> server.dcOptions = listOf(DcOption(id = server.dcId, ipAddress = "127.0.0.1", port = proxy.port)) }
            try {
                withTimeout(120_000) {
                    val client = TelegramClient(
                        ClientConfig(
                            apiId = 12345,
                            apiHash = "hash",
                            testMode = true,
                            dcs = cluster.servers.zip(proxies).map { (server, proxy) -> DcAddress(server.dcId, "127.0.0.1", proxy.port, test = true) },
                            serverKeys = listOf(FakeServerKey.shared.publicKey),
                            session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                            logger = log?.let { lines -> ProtocolLogger { line -> lines += "${System.nanoTime() / 1_000_000} $line" } },
                        ),
                    )
                    client.connect()
                    val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
                    client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                    block(cluster, client, proxies)
                    client.close()
                }
            } finally {
                proxies.forEach { it.close() }
            }
        }
    }

    private fun report(name: String, bytes: Long, millis: Long, roundTripMillis: Long = 2 * ONE_WAY_MILLIS) =
        println("transfer speed: $name ${bytes / 1024} KB in $millis ms, ${bytes * 1000 / 1024 / maxOf(millis, 1)} KB/s at a $roundTripMillis ms round trip")

    @Test
    fun aBigDownloadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() = test(fileSize = FILE_SIZE) { cluster, client, _ ->
        val size = cluster.fileBytes.size.toLong()
        val started = System.nanoTime()
        // the bytes as they are, in order, each part checked as it comes: 50 mb of parts kept and copied into one array
        // more were 300 mb of 1 mb regions the test jvm's 1 gb could not always find room in (journal 0244)
        var next = 0L
        var inFlight = 0
        val parts = ArrayList<Pair<Long, Int>>()
        client.downloadFile(location, dcId = 2, size = size).collect { part ->
            assertEquals(next, part.offset)
            val from = part.offset.toInt()
            assertTrue(Arrays.equals(cluster.fileBytes, from, from + part.bytes.size, part.bytes, 0, part.bytes.size), "the part at $from")
            next += part.bytes.size
            inFlight = maxOf(inFlight, part.inFlight)
            parts += part.offset to part.bytes.size
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        report("download", size, millis)
        assertEquals(size, next)
        // each part as asked for but the last, which the end of the file cuts
        val asked = parts.dropLast(1)
        asked.forEach { (offset, limit) ->
            assertTrue(MB % limit == 0 && offset % limit == 0L, "part of $limit bytes at $offset")
        }
        // 8 parts in flight from the first one on: a part that arrives is asked for again before the one in turn is emitted
        assertEquals(MAX_PARALLEL_DOWNLOADS, inFlight, "parts in flight")
        // of 1 mb once the pace is known: 8 parts of 512 kb at a 0.5 s round trip are 8 mb/s, four times the 2 mb/s that
        // takes 1 mb parts, and they go back down only below 512 kb/s, a 32nd of the 16 mb/s of 8 parts of 1 mb
        val small = asked.filter { (offset, limit) -> offset >= 8L * MB && limit != MAX_DOWNLOAD_PART_SIZE }
        assertTrue(small.isEmpty(), "parts under 1 mb past 8 mb: $small")
    }

    @Test
    fun aBigUploadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() = test { cluster, client, _ ->
        val bytes = Random(7).nextBytes(FILE_SIZE)
        val started = System.nanoTime()
        val events = client.uploadFile("video.mp4", UploadSource.of(bytes)).toList()
        val millis = (System.nanoTime() - started) / 1_000_000
        report("upload", bytes.size.toLong(), millis)
        val file = assertIs<InputFileBig>(assertIs<Upload.Done>(events.last()).file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        assertEquals(setOf(UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
        // 64 parts of 128 kb in flight on four sessions, 8 mb at a 0.5 s round trip. the uplink lets out two seconds of
        // what came back in a part's time, four times as many parts each round trip, more as long as parts are answered
        // within 2 s. the progress of a part counts the others still in flight
        val inFlight = events.filterIsInstance<Upload.Progress>().maxOf { it.inFlight }
        assertTrue(inFlight >= MAX_PARALLEL_UPLOADS - 1, "at most $inFlight other parts in flight")
        assertEquals(4, cluster.uploadSessions.size, "upload sessions")
    }

    @Test
    fun anUnthrottledBigDownloadKeepsTwiceTheBytesInFlight() = test(fileSize = FILE_SIZE) { cluster, client, _ ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val started = System.nanoTime()
        var received = 0L
        var inFlight = 0
        val sizes = ArrayList<Int>()
        client.downloadFile(location, dcId = 2, size = size).collect { part ->
            received += part.bytes.size
            inFlight = maxOf(inFlight, part.inFlight)
            sizes += part.bytes.size
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        report("unthrottled download", size, millis)
        assertEquals(size, received)
        // 16 parts over eight sessions, of 1 mb once half a second of them told the link is fast: 8 mb of the 50
        assertEquals(UNTHROTTLED_PARALLEL_DOWNLOADS, inFlight, "parts in flight")
        assertTrue(sizes.dropLast(1).takeLast(42).all { it == MAX_DOWNLOAD_PART_SIZE }, "parts under 1 mb late in the file: $sizes")
        assertEquals(UNTHROTTLED_FILE_SESSIONS, cluster.downloadSessions.size, "download sessions")
    }

    @Test
    fun aSongOverABadLinkBeginsAfterASmallPartWithoutSpeedLimitsToo() = test(fileSize = 6 * MB, oneWayMillis = 100) { cluster, client, proxies ->
        // a tester's song without the speed limits: its first call asked for 1 mb, which took 45 s of a link of 23 kb/s, and
        // nothing played until it was there. the link's pace is known from the pictures before it
        client.setTransferOptions(TransferOptions(unthrottled = true))
        proxies.forEach { it.downBytesPerSecond = BAD_DOWNLINK_BYTES_PER_SECOND }
        cluster.extraFiles[4_000L] = Random(17).nextBytes(PICTURE_BYTES)
        client.downloadFile(InputDocumentFileLocation(4_000L, 1, byteArrayOf(), ""), dcId = 2, size = PICTURE_BYTES.toLong()).collect {}
        val started = System.nanoTime()
        val first = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).first()
        val millis = (System.nanoTime() - started) / 1_000_000
        println("transfer speed: the first part of a song at ${BAD_DOWNLINK_BYTES_PER_SECOND / 1024} KB/s after $millis ms")
        assertEquals(0L, first.offset)
        assertEquals(DOWNLOAD_PART_SIZE, first.bytes.size)
        // two parts share the link at most: 256 kb of it, not 1 mb
        assertTrue(millis < 256L * 1024 * 1_000 / BAD_DOWNLINK_BYTES_PER_SECOND + 1_500, "$millis ms")
    }

    @Test
    fun filesDownloadingTogetherOverASlowDownlinkGoAtItsPaceOnTheirConnections() = test(fileSize = 3 * MB, oneWayMillis = 100) { cluster, client, proxies ->
        // four files at once keep 32 parts of 128 kb out on the four download sessions: the pong of a call's ping waits
        // behind seven parts on its connection, 7 s at a quarter of 4 mbit/s. taken for a stalled uplink, each session
        // dialed a second connection and moved the parts asked for there, which the server sent again
        val size = cluster.fileBytes.size.toLong()
        proxies.forEach { it.downBytesPerSecond = SLOW_DOWNLINK_BYTES_PER_SECOND }
        val receivedBefore = proxies.sumOf { it.downBytes }
        val acceptedBefore = proxies.sumOf { it.accepted }
        val started = System.nanoTime()
        val downloaded = java.util.concurrent.atomic.AtomicLong()
        coroutineScope {
            repeat(TOGETHER) { launch { client.downloadFile(location, dcId = 2, size = size).collect { downloaded.addAndGet(it.bytes.size.toLong()) } } }
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        val total = TOGETHER * size
        val received = proxies.sumOf { it.downBytes } - receivedBefore
        val linkMillis = total * 1_000 / SLOW_DOWNLINK_BYTES_PER_SECOND
        report("$TOGETHER downloads together at 4 mbit/s ($linkMillis ms of downlink), $received bytes received", total, millis, 200)
        assertEquals(total, downloaded.get())
        assertEquals(FILE_SESSIONS, proxies.sumOf { it.accepted } - acceptedBefore, "connections opened")
        // the messages around the parts are well under a percent: nothing went twice
        assertTrue(received < total + total / 100, "$received bytes received for $total")
    }

    @Test
    fun aDownloadSessionWhoseConnectionDiesIsDialedAgainWhileTheOthersBringTheirParts() {
        val log = Collections.synchronizedList(ArrayList<String>())
        test(fileSize = 16 * MB, oneWayMillis = 100, log = log) { cluster, client, proxies ->
            // a tester's vpn on wifi: a call went out on two download sessions and nothing came back on their connections
            // for 70 s, while the main session's new connection and another download session got answers within a second.
            // a file session waited up to 60 s on such a connection, and the file waited for the parts on it
            val size = cluster.fileBytes.size.toLong()
            val server = cluster.servers.first { it.dcId == 2 }
            proxies.forEach { it.downBytesPerSecond = 20_000_000L / 8 }
            var downloaded = 0L
            var droppedAt = 0L
            client.downloadFile(location, dcId = 2, size = size).collect { part ->
                downloaded += part.bytes.size
                if (droppedAt == 0L && downloaded >= 2 * MB) {
                    droppedAt = System.nanoTime()
                    // the connection that carries the next upload.getFile delivers nothing more from that call on
                    server.behaviour.silenceOnNextRpc = GetFile.CONSTRUCTOR_ID
                }
            }
            val millis = (System.nanoTime() - droppedAt) / 1_000_000
            report("download after one of its connections died", size - 2 * MB, millis, 200)
            assertEquals(size, downloaded)
            assertTrue("connection gone silent" in server.events, "no connection went silent")
            // the dead connection goes at its answer timeout as the dc answers the others, not after the 60 s a file session
            // waits on a connection while nothing at all gets through
            val lines = synchronized(log) { log.toList() }
            if (lines.none { "while the dc answers its other sessions, reconnecting" in it }) {
                val shown = lines.filter { line -> listOf("quick ack", "msgs_ack", "msg_container", "result File", "-> GetFile").none { it in line } }
                fail("no session left its dead connection for the answers of the others, the rest of the download took $millis ms after it died, from ${droppedAt / 1_000_000}:\n${shown.joinToString("\n")}")
            }
        }
    }

    @Test
    fun anAlbumAskedForBehindFilesFetchedAheadArrivesFirst() {
        val (first, last, _) = album(prefetch = DownloadPriority.Low)
        // the album's sizes go before the files fetched ahead: they take about 0.8 s of the link
        assertTrue(first < 1_500, "the first photo of the album took $first ms")
        assertTrue(last < 3_000, "the album took $last ms")
    }

    @Test
    fun filesFromOneDcStayWithinWhatItsFloodControlTakes() {
        val (_, _, floods) = album(prefetch = DownloadPriority.Normal)
        // one flood wait cuts the dc's window below the calls that brought it: only the calls on their way when it came
        // get one, none after the wait, and none once the window grew back to what the dc takes
        assertTrue(floods <= MAX_FILE_WINDOW, "$floods flood waits")
    }

    @Test
    fun aPictureAskedForWhileABigFileDownloadsOverASlowLinkComesFirst() {
        val times = picturesBehindABigFile(unthrottled = false)
        assertTrue(times.first() < 2_500, "the first picture took ${times.first()} ms, all four ${times.last()} ms")
        assertTrue(times.last() < 4_000, "the four pictures took ${times.last()} ms")
    }

    @Test
    fun aPictureAskedForWhileABigFileDownloadsWithoutSpeedLimitsComesFirstToo() {
        val times = picturesBehindABigFile(unthrottled = true)
        // up to three parts of the file are on the link before them, half a second each
        assertTrue(times.first() < 3_000, "the first picture took ${times.first()} ms, all four ${times.last()} ms")
        assertTrue(times.last() < 4_000, "the four pictures took ${times.last()} ms")
    }

    /**
     * a tester's channel over a vpn of 2 mbit/s and a 100 ms round trip: a video tapped downloads, then four tiles ask for their
     * pictures ([DownloadPriority.High]); the times of the pictures after they were asked for, sorted. a picture not there
     * after 20 s fails. his log: 21 mb of 1 mb parts asked for at once, every picture behind them for 100 s
     */
    private fun picturesBehindABigFile(unthrottled: Boolean): List<Long> {
        var measured = emptyList<Long>()
        test(fileSize = 12 * MB, oneWayMillis = 50) { cluster, client, proxies ->
            client.setTransferOptions(TransferOptions(unthrottled = unthrottled))
            proxies.forEach { it.downBytesPerSecond = VPN_DOWNLINK_BYTES_PER_SECOND }
            val random = Random(13)
            val pictures = List(4) { 3_000L + it to random.nextBytes(PICTURE_BYTES) }
            pictures.forEach { (id, bytes) -> cluster.extraFiles[id] = bytes }
            val video = launch { client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).collect {} }
            kotlinx.coroutines.delay(5_000)
            val asked = System.nanoTime()
            val times = Collections.synchronizedList(ArrayList<Long>())
            coroutineScope {
                pictures.forEach { (id, bytes) ->
                    launch {
                        val picture = InputDocumentFileLocation(id, 1, byteArrayOf(), "")
                        val got = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                            val out = java.io.ByteArrayOutputStream()
                            client.downloadFile(picture, dcId = 2, size = bytes.size.toLong(), priority = DownloadPriority.High).collect { out.write(it.bytes) }
                            out.toByteArray()
                        } ?: fail("picture $id did not come within 20 s, after ${times.size} others (speed limits ${if (unthrottled) "off" else "on"})")
                        assertContentEquals(bytes, got, "picture $id")
                        times += (System.nanoTime() - asked) / 1_000_000
                    }
                }
            }
            video.cancel()
            measured = times.sorted()
            println("transfer speed: four pictures behind a big file at 2 mbit/s, speed limits ${if (unthrottled) "off" else "on"}: after ${measured.joinToString()} ms")
        }
        return measured
    }

    /**
     * a tester's channel over a vpn: the photos and videos of the messages loaded download whole by themselves ([prefetch]),
     * then the album on screen asks for its four sizes; the dc answers `FLOOD_WAIT_2` once more than [FLOOD_ABOVE] calls are
     * in flight, then to every call until the wait is over. at a 200 ms round trip and 4 mbit/s the album's 380 kb take
     * under a second of the link. the times of the album's first and last photo after it was asked for, and the flood waits
     */
    private fun album(prefetch: DownloadPriority): Triple<Long, Long, Int> {
        var measured = Triple(0L, 0L, 0)
        test(oneWayMillis = 100) { cluster, client, proxies ->
            proxies.forEach { it.downBytesPerSecond = SLOW_DOWNLINK_BYTES_PER_SECOND }
            cluster.downloadBytesPerSecond = SLOW_DOWNLINK_BYTES_PER_SECOND
            cluster.floodGetFileAbove = FLOOD_ABOVE
            cluster.floodWaitSeconds = 2
            val random = Random(11)
            // three photos at their largest size and two videos, then the album's sizes
            val ahead = listOf(400_000, 410_000, 390_000, 3 * MB, 3 * MB + 5_000).mapIndexed { i, size -> 1_000L + i to random.nextBytes(size) }
            val album = listOf(141_072, 77_960, 89_389, 72_021).mapIndexed { i, size -> 2_000L + i to random.nextBytes(size) }
            (ahead + album).forEach { (id, bytes) -> cluster.extraFiles[id] = bytes }
            val callsBefore = cluster.getFileCalls.get()
            val started = System.nanoTime()
            val albumDone = Collections.synchronizedList(ArrayList<Long>())
            val albumStarted = java.util.concurrent.atomic.AtomicLong()
            coroutineScope {
                fun fetch(id: Long, bytes: ByteArray, priority: DownloadPriority, done: () -> Unit = {}) = launch {
                    val got = java.io.ByteArrayOutputStream()
                    client.downloadFile(InputDocumentFileLocation(id, 1, byteArrayOf(), ""), dcId = 2, size = bytes.size.toLong(), priority = priority).collect { got.write(it.bytes) }
                    assertContentEquals(bytes, got.toByteArray(), "file $id")
                    done()
                }
                ahead.forEach { (id, bytes) -> fetch(id, bytes, prefetch) }
                kotlinx.coroutines.delay(300)
                albumStarted.set(System.nanoTime())
                album.forEach { (id, bytes) -> fetch(id, bytes, DownloadPriority.Normal) { albumDone += System.nanoTime() } }
            }
            val total = (System.nanoTime() - started) / 1_000_000
            val first = (albumDone.min() - albumStarted.get()) / 1_000_000
            val last = (albumDone.max() - albumStarted.get()) / 1_000_000
            val calls = cluster.getFileCalls.get() - callsBefore
            val floods = cluster.getFileFloods.get()
            println("transfer speed: album behind $prefetch files fetched ahead, flood control above $FLOOD_ABOVE: first photo after $first ms, all four after $last ms, everything after $total ms, $calls upload.getFile calls, $floods flood waits")
            measured = Triple(first, last, floods)
        }
        return measured
    }

    private companion object {
        const val ONE_WAY_MILLIS = 250L
        const val MB = 1024 * 1024
        const val FILE_SIZE = 50 * MB + 77_777
        const val TOGETHER = 4
        const val SLOW_DOWNLINK_BYTES_PER_SECOND = 4_000_000L / 8
        const val FLOOD_ABOVE = 8
        const val VPN_DOWNLINK_BYTES_PER_SECOND = 2_000_000L / 8
        const val BAD_DOWNLINK_BYTES_PER_SECOND = 64L * 1024
        const val PICTURE_BYTES = 80_000
    }
}
