package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputFileBig
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * how fast a 50 mb file goes down and up over a network where a part takes half a second from
 * request to answer ([LatencyProxy], 250 ms each way), as the parts of the owner's downloads did
 * (median 532 ms per 512 kb part). the loopback behind the proxy has no bandwidth limit, so the
 * time is the bytes in flight over the round trip: what the parts in flight and their size allow
 */
class TransferSpeedTest {
    private val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")

    private fun test(fileSize: Int = 1024, block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit) = runBlocking {
        FakeCluster(fileSize = fileSize).use { cluster ->
            val proxies = cluster.servers.map { LatencyProxy(it.port, ONE_WAY_MILLIS) }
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
                        ),
                    )
                    client.connect()
                    val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
                    client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                    block(cluster, client)
                    client.close()
                }
            } finally {
                proxies.forEach { it.close() }
            }
        }
    }

    private fun report(name: String, bytes: Long, millis: Long) =
        println("transfer speed: $name ${bytes / 1024} KB in $millis ms, ${bytes * 1000 / 1024 / maxOf(millis, 1)} KB/s at a ${2 * ONE_WAY_MILLIS} ms round trip")

    @Test
    fun aBigDownloadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() = test(fileSize = FILE_SIZE) { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        val started = System.nanoTime()
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        val millis = (System.nanoTime() - started) / 1_000_000
        report("download", size, millis)
        // the bytes as they are, in order, each part within the rules of upload.getFile
        val out = java.io.ByteArrayOutputStream()
        parts.forEach { part ->
            assertEquals(out.size().toLong(), part.offset)
            out.write(part.bytes)
        }
        assertContentEquals(cluster.fileBytes, out.toByteArray())
        cluster.downloadedOffsets.zip(cluster.downloadedLimits).forEach { (offset, limit) ->
            assertTrue(MB % limit == 0 && offset % limit == 0L, "part of $limit bytes at $offset")
        }
        // 4 mb in flight (8 parts of 512 kb, fewer behind a slow one) at a 0.5 s round trip is 8 mb/s at most: 8.1 s here
        // before; 8 parts of 1 mb past the first round trip make it 16 mb/s, 4.4 s with the ramp and the connects
        assertTrue(millis < BOUND_MILLIS, "the download took $millis ms")
    }

    @Test
    fun aBigUploadKeepsEnoughBytesInFlightForAHalfSecondRoundTrip() = test { cluster, client ->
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
    fun anUnthrottledBigDownloadKeepsTwiceTheBytesInFlight() = test(fileSize = FILE_SIZE) { cluster, client ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val started = System.nanoTime()
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        val millis = (System.nanoTime() - started) / 1_000_000
        report("unthrottled download", size, millis)
        assertEquals(size, parts.sumOf { it.bytes.size.toLong() })
        // 16 parts of 1 mb from the first round trip on, over eight sessions: 32 mb/s at most
        assertTrue(millis < UNTHROTTLED_BOUND_MILLIS, "the download took $millis ms")
    }

    private companion object {
        const val ONE_WAY_MILLIS = 250L
        const val MB = 1024 * 1024
        const val FILE_SIZE = 50 * MB + 77_777
        const val BOUND_MILLIS = 6_000L
        const val UNTHROTTLED_BOUND_MILLIS = 4_000L
    }
}
