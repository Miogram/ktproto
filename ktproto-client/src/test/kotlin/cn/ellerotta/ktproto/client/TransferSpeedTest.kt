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
import kotlinx.coroutines.flow.last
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
        client.downloadFile(location, dcId = 2, size = size).collect { part ->
            assertEquals(next, part.offset)
            val from = part.offset.toInt()
            assertTrue(Arrays.equals(cluster.fileBytes, from, from + part.bytes.size, part.bytes, 0, part.bytes.size), "the part at $from")
            next += part.bytes.size
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        report("download", size, millis)
        assertEquals(size, next)
        cluster.downloadedOffsets.zip(cluster.downloadedLimits).forEach { (offset, limit) ->
            assertTrue(MB % limit == 0 && offset % limit == 0L, "part of $limit bytes at $offset")
        }
        // 4 mb in flight (8 parts of 512 kb, fewer behind a slow one) at a 0.5 s round trip is 8 mb/s at most: 8.1 s here
        // before; 8 parts of 1 mb past the first round trip make it 16 mb/s, 4.4 s with the ramp and the connects
        assertTrue(millis < BOUND_MILLIS, "the download took $millis ms")
    }

    @Test
    fun aBigUploadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() = test { cluster, client, _ ->
        val bytes = Random(7).nextBytes(FILE_SIZE)
        val started = System.nanoTime()
        val done = assertIs<Upload.Done>(client.uploadFile("video.mp4", UploadSource.of(bytes)).last())
        val millis = (System.nanoTime() - started) / 1_000_000
        report("upload", bytes.size.toLong(), millis)
        val file = assertIs<InputFileBig>(done.file)
        assertContentEquals(bytes, cluster.uploadedFile(file.id, file.parts))
        // 2 mb in flight (4 parts of 512 kb) on one session at a 0.5 s round trip is 4 mb/s: 14.1 s here before;
        // 16 parts on four sessions make it 16 mb/s, 3.8 s
        assertTrue(millis < BOUND_MILLIS, "the upload took $millis ms")
        assertEquals(4, cluster.uploadSessions.size, "upload sessions")
    }

    @Test
    fun anUnthrottledBigDownloadKeepsTwiceTheBytesInFlight() = test(fileSize = FILE_SIZE) { cluster, client, _ ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val started = System.nanoTime()
        var received = 0L
        client.downloadFile(location, dcId = 2, size = size).collect { received += it.bytes.size }
        val millis = (System.nanoTime() - started) / 1_000_000
        report("unthrottled download", size, millis)
        assertEquals(size, received)
        // 16 parts of 1 mb from the first round trip on, over eight sessions: 32 mb/s at most
        assertTrue(millis < UNTHROTTLED_BOUND_MILLIS, "the download took $millis ms")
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
        // the messages around the parts are well under a percent
        assertTrue(received < total + total / 100, "$received bytes received for $total")
        assertTrue(millis < linkMillis * 5 / 4, "the downloads took $millis ms, the downlink $linkMillis ms")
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
            // 14 mb at 2.5 mb/s take 5.6 s; the dead connection goes at the 4 s answer timeout, not after 60 s
            if (millis >= 20_000) {
                val lines = synchronized(log) { log.filter { line -> listOf("quick ack", "msgs_ack", "msg_container", "result File", "-> GetFile").none { it in line } } }
                fail("the rest of the download took $millis ms after a connection died, from ${droppedAt / 1_000_000}:\n${lines.joinToString("\n")}")
            }
        }
    }

    private companion object {
        const val ONE_WAY_MILLIS = 250L
        const val MB = 1024 * 1024
        const val FILE_SIZE = 50 * MB + 77_777
        const val BOUND_MILLIS = 6_000L
        const val UNTHROTTLED_BOUND_MILLIS = 4_000L
        const val TOGETHER = 4
        const val SLOW_DOWNLINK_BYTES_PER_SECOND = 4_000_000L / 8
    }
}
