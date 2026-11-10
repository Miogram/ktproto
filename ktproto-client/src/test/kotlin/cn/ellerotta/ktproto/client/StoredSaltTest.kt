package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.ServerSalts
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** the server salt is stored with the auth key, so a restored session does not start with `bad_server_salt` */
class StoredSaltTest {
    private fun config(cluster: FakeCluster, storage: SessionStorage) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        storage = storage,
        session = SessionConfig(reconnectDelayMillis = 100),
        // with pfs every connection uses a fresh temporary key with its own salt; stored salts serve the permanent key
        perfectForwardSecrecy = false,
    )

    private fun test(block: suspend (FakeCluster, File) -> Unit) = runBlocking {
        val file = Files.createTempFile("ktproto", ".session").toFile()
        file.delete()
        try {
            FakeCluster(2).use { cluster -> withTimeout(90_000) { block(cluster, file) } }
        } finally {
            file.delete()
        }
    }

    private suspend fun TelegramClient.login(phone: String): User {
        val sent = assertIs<SentCode>(invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings())))
        val authorization = invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = phone[5].toString().repeat(5)))
        return assertIs<User>(assertIs<Authorization>(authorization).user)
    }

    private suspend fun storedSalts(file: File, until: (ServerSalts) -> Boolean): ServerSalts = withTimeout(10_000) {
        var salts: ServerSalts? = null
        while (salts == null) {
            salts = FileSessionStorage(file).load()?.salts?.get(2)?.takeIf(until)
            if (salts == null) delay(20)
        }
        salts
    }

    private fun badSalts(cluster: FakeCluster) = cluster.dc(2).events.count { it == "bad_server_salt" }

    @Test
    fun restoredSessionStartsWithTheStoredSalt() = test { cluster, file ->
        val first = TelegramClient(config(cluster, FileSessionStorage(file)))
        first.connect()
        val user = first.login("9996625555")
        // the future salts with their validity are stored once they arrive
        val saved = storedSalts(file) { it.future.isNotEmpty() }
        assertEquals(saved.current, saved.future.first().salt)
        first.close()
        assertEquals(0, badSalts(cluster))

        val second = TelegramClient(config(cluster, FileSessionStorage(file)))
        second.connect()
        val users = second.invoke(GetUsers(listOf(InputUserSelf)))
        assertEquals(user.id, (users.single() as User).id)
        assertEquals(0, badSalts(cluster), "the first message of the restored key used the stored salt")
        second.close()
    }

    @Test
    fun staleStoredSaltIsReplacedAndSaved() = test { cluster, file ->
        val first = TelegramClient(config(cluster, FileSessionStorage(file)))
        first.connect()
        val old = storedSalts(file) { it.future.isNotEmpty() }
        first.close()

        // the server moved on to another salt while the app was closed
        cluster.dc(2).behaviour.rotateSaltOnce = true
        val second = TelegramClient(config(cluster, FileSessionStorage(file)))
        // connect returns the stored config once the connection is up, the call is the first message
        second.connect()
        second.invoke(GetNearestDc)
        // every message sent with the stale salt before the answer came back is refused once
        val refused = badSalts(cluster)
        assertTrue(refused >= 1)
        // the last of the saves: new_session_created stores the new salt with the old future salts, bad_server_salt
        // none, get_future_salts the new ones; closing after the first left the old future salts on disk
        val fresh = storedSalts(file) { it.current != old.current && it.future.isNotEmpty() && it.future != old.future }
        assertNotEquals(old.current, fresh.current)
        second.close()

        val third = TelegramClient(config(cluster, FileSessionStorage(file)))
        third.connect()
        third.invoke(GetNearestDc)
        assertEquals(refused, badSalts(cluster), "the salt learned from bad_server_salt was stored")
        third.close()
    }

    @Test
    fun version1SessionLoadsWithoutSalts() {
        val key = ByteArray(256) { it.toByte() }
        val w = TlWriter()
        w.writeInt(1)
        w.writeInt(2)
        w.writeBool(true)
        w.writeBareVector(listOf(2 to key)) { writeInt(it.first); writeBytes(it.second) }
        w.writeBareVector(listOf(2)) { writeInt(it) }
        w.writeLong(77L)
        w.writeBareVector(listOf(DcAddress(2, "149.154.167.40", 443, test = true))) {
            writeInt(it.id)
            writeString(it.host)
            writeInt(it.port)
            writeBool(it.test)
            writeBool(it.media)
        }
        val session = StoredSession.decode(w.toByteArray())
        assertEquals(2, session.homeDcId)
        assertContentEquals(key, assertNotNull(session.authKeys[2]))
        assertEquals(setOf(2), session.authorizedDcs)
        assertEquals(77L, session.userId)
        assertEquals("149.154.167.40", session.dcs.single().host)
        assertTrue(session.salts.isEmpty())
        // saved again it becomes the current version and keeps everything
        assertEquals(session, StoredSession.decode(session.encode()))
    }

    @Test
    fun version2SessionLoadsWithoutKeyCreationTimes() {
        val salts = ServerSalts(5L, listOf(FutureSalt(validSince = 100, validUntil = 1900, salt = 5L)))
        val w = TlWriter()
        w.writeInt(2)
        w.writeInt(2)
        w.writeBool(true)
        w.writeBareVector(listOf(2 to ByteArray(256))) { writeInt(it.first); writeBytes(it.second) }
        w.writeBareVector(emptyList<Int>()) { writeInt(it) }
        w.writeLong(0L)
        w.writeBareVector(emptyList<DcAddress>()) { writeInt(it.id) }
        w.writeBareVector(listOf(2 to salts)) { (dc, s) ->
            writeInt(dc)
            writeLong(s.current)
            writeBareVector(s.future) { writeInt(it.validSince); writeInt(it.validUntil); writeLong(it.salt) }
        }
        val session = StoredSession.decode(w.toByteArray())
        assertEquals(salts, session.salts[2])
        assertTrue(session.authKeyCreatedAt.isEmpty())
        assertEquals(session, StoredSession.decode(session.encode()))
    }

    @Test
    fun keyCreationTimesSurviveEncoding() {
        val session = StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to ByteArray(256)), authKeyCreatedAt = mapOf(2 to 1_700_000_000_123L))
        assertEquals(mapOf(2 to 1_700_000_000_123L), StoredSession.decode(session.encode()).authKeyCreatedAt)
    }

    @Test
    fun saltsSurviveEncoding() {
        val salts = ServerSalts(5L, listOf(FutureSalt(validSince = 100, validUntil = 1900, salt = 5L), FutureSalt(1800, 3600, -7L)))
        val session = StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to ByteArray(256)), salts = mapOf(2 to salts))
        assertEquals(salts, StoredSession.decode(session.encode()).salts[2])
    }
}
