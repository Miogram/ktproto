package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** a software key stands in for the android keystore key */
class EncryptedSessionStorageTest {
    private val dir: File = Files.createTempDirectory("ktproto").toFile()
    private val file = File(dir, "default.session")
    private val key = newKey()
    private val authKey = ByteArray(256) { (it * 31 + 7).toByte() }
    private val session = StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to authKey), authorizedDcs = setOf(2), userId = 42)

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun roundTripWithoutPlaintextOnDisk() = runTest {
        val storage = EncryptedSessionStorage(file) { key }
        assertNull(storage.load())
        storage.save(session)
        val bytes = file.readBytes()
        assertEquals("KTPE", bytes.copyOf(4).decodeToString())
        assertFalse(bytes.containsSlice(authKey.copyOf(32)), "auth key must not be stored in the clear")
        assertEquals(session, storage.load())
        // a fresh iv every time
        storage.save(session)
        assertFalse(bytes.contentEquals(file.readBytes()))
        storage.clear()
        assertNull(storage.load())
    }

    @Test
    fun tamperingWrongKeyAndRenamingLoadAsNoSession() = runTest {
        EncryptedSessionStorage(file) { key }.save(session)
        val good = file.readBytes()

        file.writeBytes(good.copyOf().also { it[it.size - 20] = (it[it.size - 20].toInt() xor 1).toByte() })
        assertNull(EncryptedSessionStorage(file) { key }.load())

        file.writeBytes(good)
        assertNull(EncryptedSessionStorage(file) { newKey() }.load())

        val other = File(dir, "other.session")
        other.writeBytes(good)
        assertNull(EncryptedSessionStorage(other) { key }.load(), "the file name is authenticated")

        file.writeBytes(good.copyOf(20))
        assertNull(EncryptedSessionStorage(file) { key }.load())
    }

    @Test
    fun aPlantedPlaintextSessionLoadsAsNoSession() = runTest {
        // someone who can write the app's files plants a session of their own account
        val planted = session.copy(userId = 666, authKeys = mapOf(2 to ByteArray(256) { 6 }))
        FileSessionStorage(file).save(planted)
        val storage = EncryptedSessionStorage(file) { key }
        assertNull(storage.load())
        assertEquals(planted, FileSessionStorage(file).load(), "the file is not sealed under the key")
        storage.save(session)
        assertEquals(session, storage.load())
    }

    @Test
    fun plaintextSessionIsMigratedOnlyWhenAsked() = runTest {
        FileSessionStorage(file).save(session)
        val storage = EncryptedSessionStorage(file, migratePlaintext = true) { key }
        assertEquals(session, storage.load())
        assertEquals("KTPE", file.readBytes().copyOf(4).decodeToString())
        assertEquals(session, storage.load())
        assertNull(FileSessionStorage(file).load(), "the old reader cannot parse the encrypted file")
    }

    @Test
    fun concurrentSavesLeaveAValidFile() = runTest {
        val storage = EncryptedSessionStorage(file) { key }
        val sessions = (1..20).map { session.copy(userId = it.toLong()) }
        sessions.map { async { storage.save(it) } }.awaitAll()
        val loaded = storage.load()
        assertTrue(loaded in sessions)
    }

    @Test
    fun theKeyWrapsAFileKeyAndIsUsedOncePerProcess() = runTest {
        // every call of the provider is one keystore operation on a phone
        var uses = 0
        val storage = EncryptedSessionStorage(file) { uses++; key }
        repeat(5) { storage.save(session.copy(userId = it.toLong())) }
        assertEquals(1, uses, "one wrap for the file key, then software aes")
        val bytes = file.readBytes()
        assertEquals(2, bytes[4].toInt(), "format 2")
        assertEquals(session.copy(userId = 4), storage.load())
        assertEquals(1, uses)

        // a new process unwraps the file key once and seals with it
        var next = 0
        val restarted = EncryptedSessionStorage(file) { next++; key }
        assertEquals(session.copy(userId = 4), restarted.load())
        restarted.save(session)
        assertEquals(session, restarted.load())
        assertEquals(1, next)
        assertTrue(file.readBytes().copyOfRange(5, 65).contentEquals(bytes.copyOfRange(5, 65)), "the same wrapped file key")
    }

    @Test
    fun aTamperedWrappedKeyLoadsAsNoSession() = runTest {
        EncryptedSessionStorage(file) { key }.save(session)
        val good = file.readBytes()
        // in the wrapped key's iv, in the wrapped key, and in the contents' iv
        for (at in listOf(6, 30, 70)) {
            file.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })
            assertNull(EncryptedSessionStorage(file) { key }.load(), "a change at $at")
        }
    }

    @Test
    fun aFormatOneFileOpensAndIsSealedAgain() = runTest {
        file.writeBytes(GcmEnvelope(file.name) { key }.sealDirect(session.encode()))
        assertEquals(1, file.readBytes()[4].toInt())
        var uses = 0
        val storage = EncryptedSessionStorage(file) { uses++; key }
        assertEquals(session, storage.load())
        assertEquals(2, file.readBytes()[4].toInt(), "rewritten in format 2")
        assertEquals(2, uses, "the old file under the key itself, then the new file key's wrap")
        assertEquals(session, EncryptedSessionStorage(file) { key }.load())
        file.writeBytes(GcmEnvelope(file.name) { key }.sealDirect(session.encode()))
        assertNull(EncryptedSessionStorage(file) { newKey() }.load(), "a format 1 file under another key")
    }

    @Test
    fun aFileThatCanNeverOpenIsMovedAsideNotOverwritten() = runTest {
        EncryptedSessionStorage(file) { key }.save(session)
        val good = file.readBytes()
        // the key that sealed it is gone: a new one stands in its place
        val storage = EncryptedSessionStorage(file) { newKey() }
        assertNull(storage.load())
        val aside = File(dir, "default.session.unreadable")
        assertContentEquals(good, aside.readBytes(), "the old session is kept aside")
        assertFalse(file.exists())
        storage.save(session.copy(userId = 7))
        assertContentEquals(good, aside.readBytes(), "a new session does not replace it")
        assertEquals(session, StoredSession.decode(GcmEnvelope(file.name) { key }.open(aside.readBytes())))
        storage.clear()
        assertFalse(aside.exists(), "a logout takes it too")
    }

    @Test
    fun aKeyStoreThatFailsNowLeavesTheFileAlone() = runTest {
        EncryptedSessionStorage(file) { key }.save(session)
        val good = file.readBytes()
        val failing = EncryptedSessionStorage(file) { throw KeyStoreException("keystore busy") }
        assertFailsWith<KeyStoreException> { failing.load() }
        assertFailsWith<KeyStoreException> { failing.update { it.copy(userId = 7) } }
        assertContentEquals(good, file.readBytes())
        assertFalse(File(dir, "default.session.unreadable").exists())
        assertEquals(session, EncryptedSessionStorage(file) { key }.load(), "the next try opens it")
    }

    @Test
    fun aClientWhoseSessionCannotBeDecryptedNowDoesNotStartOver() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val first = TelegramClient(clientConfig(cluster, EncryptedSessionStorage(file) { key }))
                first.connect()
                val sent = first.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
                first.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                first.close()
                val stored = file.readBytes()
                val userId = assertNotNull(EncryptedSessionStorage(file) { key }.load()?.userId)

                // the key store fails once while the session is read, then works: the new key's save would succeed
                var calls = 0
                val failing = TelegramClient(clientConfig(cluster, EncryptedSessionStorage(file) { if (calls++ == 0) throw KeyStoreException("keystore busy") else key }))
                assertFailsWith<KeyStoreException> { failing.connect() }
                failing.close()
                assertContentEquals(stored, file.readBytes(), "no new key replaced the session")

                val again = TelegramClient(clientConfig(cluster, EncryptedSessionStorage(file) { key }))
                assertEquals(userId, again.loadedUserId())
                again.close()
            }
        }
    }

    private fun clientConfig(cluster: FakeCluster, storage: SessionStorage) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        storage = storage,
    )

    private fun ByteArray.containsSlice(slice: ByteArray): Boolean =
        (0..size - slice.size).any { start -> slice.indices.all { this[start + it] == slice[it] } }
}
