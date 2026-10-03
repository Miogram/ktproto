package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DownloadTest {
    private val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")

    private fun test(
        homeDc: Int = 2,
        fileSize: Int = 7 * DOWNLOAD_PART_SIZE + 333_333,
        block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit,
    ) = runBlocking {
        FakeCluster(fileSize = fileSize).use { cluster ->
            withTimeout(120_000) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        defaultDcId = homeDc,
                        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                    ),
                )
                client.connect()
                val phone = "99966${homeDc}1234"
                val sent = client.invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
                client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = homeDc.toString().repeat(5)))
                block(cluster, client)
                client.close()
            }
        }
    }

    private fun List<FilePart>.joined(): ByteArray = fold(ByteArray(0)) { acc, part -> acc + part.bytes }

    @Test
    fun parallelPartsAreEmittedInFileOrder() = test { cluster, client ->
        // the first part fails once, so later parts finish before it
        cluster.failDownloadOffsetsOnce += 0L
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size, parallel = 4).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(List(parts.size) { it.toLong() * DOWNLOAD_PART_SIZE }, parts.map { it.offset })
        assertEquals(size, parts.last().downloaded)
        // parts 1-3 were answered before the retried part 0, and nothing after them: 4 in flight at most
        assertEquals(listOf(1L, 2L, 3L, 0L).map { it * DOWNLOAD_PART_SIZE }, cluster.downloadedOffsets.take(4))
        assertEquals(parts.size, cluster.downloadedOffsets.size)
    }

    @Test
    fun downloadsResumeAtAnOffset() = test { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        val seek = 700_000L
        val parts = client.downloadFile(location, dcId = 2, size = size, offset = seek).toList()
        assertEquals(seek, parts.first().offset)
        assertContentEquals(cluster.fileBytes.copyOfRange(seek.toInt(), size.toInt()), parts.joined())
        // without a size the parts come one by one until the short last part
        val resumed = client.downloadFile(location, dcId = 2, offset = 2L * DOWNLOAD_PART_SIZE).toList()
        assertContentEquals(cluster.fileBytes.copyOfRange(2 * DOWNLOAD_PART_SIZE, size.toInt()), resumed.joined())
        assertEquals(null, resumed.first().total)
        assertTrue(client.downloadFile(location, dcId = 2, size = size, offset = size).toList().isEmpty())
    }

    @Test
    fun fileMigrationMidDownloadMovesTheWorkers() = test(homeDc = 1) { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        var moved = false
        val parts = client.downloadFile(location, dcId = 2, size = size)
            .onEach {
                if (!moved) {
                    moved = true
                    cluster.fileDcId = 1
                }
            }
            .toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // the parts started after the move were answered FILE_MIGRATE_1 by dc 2 and fetched from dc 1
        assertTrue((cluster.dc(1).executions[GetFile.CONSTRUCTOR_ID] ?: 0) > 0)
    }

    @Test
    fun theServerRejectsRangesThatBreakTheRules() = test { _, client ->
        suspend fun error(offset: Long, limit: Int, precise: Boolean = false) =
            assertFailsWith<RpcException> { client.invokeOn(2, GetFile(precise = precise, location = location, offset = offset, limit = limit)) }.errorMessage
        assertEquals("OFFSET_INVALID", error(1024, 4096))
        assertEquals("LIMIT_INVALID", error(0, 3 * 4096))
        assertEquals("LIMIT_INVALID", error(DOWNLOAD_PART_SIZE + 4096L, DOWNLOAD_PART_SIZE))
        assertEquals("LIMIT_INVALID", error(0, 2 * 1024 * 1024, precise = true))
        assertEquals(1024, client.invokeOn(2, GetFile(precise = true, location = location, offset = 1024, limit = 1024)).let {
            (it as cn.ellerotta.ktproto.api.types.upload.File).bytes.size
        })
    }
}
