package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.types.CodeSettings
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
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UploadTest {
    private fun test(
        login: Boolean = true,
        floodWaitThresholdSeconds: Int = 10,
        block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit,
    ) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(120_000) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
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
    fun smallFileWithMd5() = test { cluster, client ->
        val bytes = Random(1).nextBytes(1_300_000)
        val events = client.uploadFile("photo.jpg", UploadSource.of(bytes)).toList()
        val done = assertIs<Upload.Done>(events.last())
        val file = assertIs<InputFile>(done.file)
        assertEquals(3, file.parts)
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
        assertEquals(21, file.parts)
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
        // only the upload sessions went to the media address, one for each of the two parts in flight
        assertEquals(2, dc.events.count { it == "media connection" })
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
            override val size: Long = MAX_UPLOAD_PARTS.toLong() * UPLOAD_PART_SIZE + 1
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
        // the part size stays the largest telegram takes, 512 kb, only the last one shorter
        assertEquals(setOf(UPLOAD_PART_SIZE), cluster.uploadedParts(file.id).values.toList().dropLast(1).map { it.size }.toSet())
        assertEquals(UNTHROTTLED_FILE_SESSIONS, cluster.uploadSessions.size)
    }
}
