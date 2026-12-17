package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MessageCipher
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.longToBytesLe
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.testing.encryptPushPayload
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import javax.crypto.KeyGenerator
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PushTest {
    private val secret = Random(1).nextBytes(256)

    private val json = """
        {"data":{"loc_key":"CHAT_MESSAGE_TEXT","loc_args":["Ann Lee","Book club","see you \u00e0 8"],
        "user_id":"1234","badge":3,"sound":"default",
        "custom":{"chat_id":"241233","msg_id":"123","chat_from_id":"77","mention":"1","messages":"1,2, 3"}}}
    """.trimIndent()

    @Test
    fun decryptsAPayloadEncryptedLikeThePage() {
        val push = PushNotification.decrypt(encryptPushPayload(json, secret), secret)
        assertEquals("CHAT_MESSAGE_TEXT", push.locKey)
        assertEquals(listOf("Ann Lee", "Book club", "see you à 8"), push.locArgs)
        assertEquals(1234L, push.userId)
        assertEquals(241233L, push.chatId)
        assertNull(push.channelId)
        assertNull(push.fromId)
        assertEquals(123, push.msgId)
        assertEquals(77L, push.chatFromId)
        assertTrue(push.mention)
        assertEquals(false, push.silent)
        assertEquals(listOf(1, 2, 3), push.messages)
        assertEquals(3, push.badge)
        assertEquals("default", push.sound)
        assertEquals("241233", push.custom["chat_id"])
        assertTrue(push.raw["data"] is Map<*, *>)
    }

    @Test
    fun decryptsAKnownPayload() {
        // made by the kotlin aes-ige and key derivation this library had before its native crypto: a 256 byte secret of
        // (i * 5 + 7), padding bytes (i * 17) at their plaintext offset i
        val known = "_1cvgA3TVeH3ew09PLTCoG2LCMyCLndrBRLHed7zEdmhgBDiSemh26lHhTmsSx3XTnLBtUznWK9zC6QsfG0QIJ3fvSlYDywhtqbWzOGNec4NUFYEsPh4Ig"
        val knownSecret = ByteArray(256) { (it * 5 + 7).toByte() }
        assertEquals("""{"loc_key":"MESSAGE_TEXT","loc_args":["A","hi"]}""", PushNotification.decryptJson(known, knownSecret))
    }

    @Test
    fun readsPushesWithoutADataObjectAndWithACustomString() {
        val push = PushNotification.parse("""{"loc_key":"MESSAGE_DELETED","custom":"{\"from_id\":42,\"messages\":\"5,6\"}","badge":"0"}""")
        assertEquals("MESSAGE_DELETED", push.locKey)
        assertEquals(42L, push.fromId)
        assertEquals(listOf(5, 6), push.messages)
        assertEquals(0, push.badge)
        assertEquals(emptyList(), push.locArgs)
    }

    @Test
    fun aTamperedPayloadIsRejected() {
        val bytes = Base64.getUrlDecoder().decode(encryptPushPayload(json, secret))
        for (index in listOf(8, 30, bytes.size - 1)) {
            val tampered = bytes.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            val e = assertFailsWith<SecurityCheckException> { PushNotification.decrypt(Base64.getUrlEncoder().encodeToString(tampered), secret) }
            assertTrue("msg_key" in e.message.orEmpty(), e.message)
        }
        val cut = bytes.copyOf(bytes.size - 16)
        assertFailsWith<SecurityCheckException> { PushNotification.decrypt(Base64.getUrlEncoder().encodeToString(cut), secret) }
    }

    @Test
    fun anotherKeyIdIsRejected() {
        val payload = encryptPushPayload(json, Random(2).nextBytes(256))
        val e = assertFailsWith<SecurityCheckException> { PushNotification.decrypt(payload, secret) }
        assertTrue("auth_key_id" in e.message.orEmpty(), e.message)
    }

    @Test
    fun aLengthOrPaddingOutsideTheRulesIsRejected() {
        // a valid msg_key over a length prefix that does not leave 12 to 1024 bytes of padding
        for ((length, size) in listOf(100 to 64, 40 to 48, 4 to 1056, -1 to 32)) {
            val e = assertFailsWith<SecurityCheckException> { PushNotification.decrypt(encrypt(length, size), secret) }
            assertTrue("length" in e.message.orEmpty(), e.message)
        }
    }

    /** a payload of [size] plaintext bytes whose length prefix says [length], encrypted correctly */
    private fun encrypt(length: Int, size: Int): String {
        val data = longToBytesLe(AuthKey(secret).id) + ByteArray(16) + Random(3).nextBytes(size)
        longToBytesLe(length.toLong()).copyInto(data, MessageCipher.HEAD, 0, 4)
        MessageCipher.seal(secret, fromServer = true, data)
        return Base64.getUrlEncoder().encodeToString(data)
    }

    @Test
    fun registerKeepsTheSecretWithTheSessionAndUnregisterDropsIt() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val storage = InMemorySessionStorage()
                val client = TelegramClient(config(cluster, storage))
                client.connect()
                client.login()
                assertTrue(client.registerPushDevice("fcm-token"))
                val device = assertNotNull(cluster.push.device("fcm-token"))
                assertEquals(PushTokenType.FCM, device.tokenType)
                assertEquals(false, device.appSandbox)
                assertEquals(false, device.noMuted)
                assertEquals(256, device.secret.size)
                assertContentEquals(device.secret, storage.load()?.pushSecret)
                val first = device.secret

                val data = cluster.push.fcmData("fcm-token", """{"loc_key":"MESSAGE_TEXT","loc_args":["Ann","hi"],"custom":{"from_id":"7","msg_id":"9"}}""")
                val push = assertNotNull(client.decryptPush(data.getValue("p")))
                assertEquals("MESSAGE_TEXT", push.locKey)
                assertEquals(7L, push.fromId)

                // registering again, as telegram asks on every start, keeps the secret; no_muted is sent when asked
                client.registerPushDevice("fcm-token", noMuted = true)
                assertContentEquals(first, cluster.push.device("fcm-token")?.secret)
                assertEquals(true, cluster.push.device("fcm-token")?.noMuted)
                assertEquals(listOf(false, true), cluster.push.registerRequests.map { it.noMuted })
                client.close()

                // a restarted client decrypts with the stored secret, without connecting
                val restarted = TelegramClient(config(cluster, storage))
                assertEquals(9, restarted.decryptPush(cluster.push.fcmData("fcm-token", """{"custom":{"msg_id":9}}""").getValue("p"))?.msgId)
                restarted.connect()
                assertTrue(restarted.unregisterPushDevice("fcm-token"))
                assertNull(cluster.push.device("fcm-token"))
                assertEquals(listOf("fcm-token"), cluster.push.unregisterRequests)
                assertNull(storage.load()?.pushSecret)
                assertNull(restarted.decryptPush(data.getValue("p")))
                restarted.close()
            }
        }
    }

    @Test
    fun aRefusedRegistrationStoresNoSecretAndTheNextOneWorks() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val storage = InMemorySessionStorage()
                val client = TelegramClient(config(cluster, storage))
                client.connect()
                client.login()
                cluster.push.registerErrors += FakeAnswer.Error(400, "TOKEN_INVALID")
                assertEquals("TOKEN_INVALID", assertFailsWith<RpcException> { client.registerPushDevice("fcm-token") }.errorMessage)
                assertTrue(cluster.push.registerRequests.isEmpty())
                assertNull(storage.load()?.pushSecret)
                assertTrue(client.registerPushDevice("fcm-token"))
                assertContentEquals(cluster.push.device("fcm-token")?.secret, storage.load()?.pushSecret)
                client.close()
            }
        }
    }

    @Test
    fun aPushedDcAddressIsTriedFirstByTheNextConnection() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                // the only address the client has for dc 2 is dead; the push brings the live one
                val dead = DcAddress(2, "127.0.0.1", 1, test = true)
                val live = cluster.dc(2).address
                val deadConfig = config(cluster, InMemorySessionStorage()).copy(dcs = listOf(dead))
                val blind = TelegramClient(deadConfig)
                assertFailsWith<Exception> { withTimeout(3_000) { blind.connect() } }
                blind.close()

                val storage = InMemorySessionStorage()
                val client = TelegramClient(deadConfig.copy(storage = storage))
                assertTrue(client.applyDcUpdate(2, "${live.host}:${live.port}"))
                assertEquals(listOf(DcAddress(2, live.host, live.port, test = true), dead), client.dcs)
                assertEquals(live.port, storage.load()?.dcs?.first()?.port, "kept for the next process")
                client.connect()
                assertEquals(ClientState.Ready, client.state.value)
                client.close()
            }
        }
    }

    @Test
    fun aPushedDcAddressCanBeStoredWithoutAClient() = runBlocking {
        val known = listOf(DcAddress(1, "149.154.175.50", 443), DcAddress(2, "149.154.167.51", 443))
        val storage = InMemorySessionStorage(StoredSession(homeDcId = 2, testMode = false, userId = 7, dcs = known))
        assertTrue(storage.applyDcUpdate(2, "91.108.56.1:5222"))
        assertEquals(listOf(DcAddress(2, "91.108.56.1", 5222), known[0], known[1]), storage.load()?.dcs)
        assertEquals(7L, storage.load()?.userId)
        // the same address again moves to the front once, it is not listed twice
        assertTrue(storage.applyDcUpdate(1, "149.154.175.50:443"))
        assertEquals(listOf(known[0], DcAddress(2, "91.108.56.1", 5222), known[1]), storage.load()?.dcs)
        // an ipv6 address in brackets
        assertTrue(storage.applyDcUpdate(2, "[2001:b28:f23d:f001::a]:443"))
        assertEquals(DcAddress(2, "2001:b28:f23d:f001::a", 443, ipv6 = true), storage.load()?.dcs?.first())

        // an ipv4-mapped ipv6 address
        assertTrue(storage.applyDcUpdate(2, "[::ffff:91.108.56.1]:443"))

        // refused: no address, a port out of range, an empty host, a dc id below 1, nothing stored
        for (bad in listOf("", "no-port", "1.2.3.4:0", "1.2.3.4:70000", ":443", "1.2.3.4:x", "[::1")) assertFalse(storage.applyDcUpdate(2, bad), bad)
        // host names (resolved by whoever controls dns) and malformed literals
        val names = listOf(
            "dc2.evil.example:443", "localhost:443", "[dc2.evil.example]:443", "1.2.3:443", "1.2.3.256:443", "01.2.3.4:443",
            "1.2.3.4.5:443", "+1.2.3.4:443", "[fe80::1%25en0]:443", "[2001:db8::1::2]:443", "[2001:db8:1:2:3:4:5:6:7]:443",
            "[12345::1]:443", "[1.2.3.4::]:443", "[::ffff:1.2.3.256]:443",
        )
        for (bad in names) assertFalse(storage.applyDcUpdate(2, bad), bad)
        assertFalse(storage.applyDcUpdate(0, "1.2.3.4:443"))
        assertEquals(5, storage.load()?.dcs?.size ?: -1, "the list kept its length after the refused ones")
        assertFalse(InMemorySessionStorage().applyDcUpdate(2, "1.2.3.4:443"), "no session, no list")
    }

    @Test
    fun aPushedDcAddressDoesNotPutBackAnOlderSession() = runBlocking {
        val dir = Files.createTempDirectory("ktproto").toFile()
        try {
            val file = File(dir, "default.session")
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val known = listOf(DcAddress(2, "149.154.167.51", 443))
            // the storage of a client running on the same file
            val running = EncryptedSessionStorage(file) { key }
            running.save(StoredSession(homeDcId = 2, testMode = false, userId = 7, dcs = known))
            // the push handler's storage opens the file through a key store that takes its time
            val unwrapping = CountDownLatch(1)
            val release = CountDownLatch(1)
            val push = EncryptedSessionStorage(file) { unwrapping.countDown(); release.await(); key }
            val dcUpdate = async(Dispatchers.IO) { push.applyDcUpdate(2, "91.108.56.1:5222") }
            withContext(Dispatchers.IO) { unwrapping.await() }
            // meanwhile the client saves a newer session
            val newer = StoredSession(homeDcId = 4, testMode = false, userId = 8, dcs = known, authKeys = mapOf(4 to ByteArray(256) { 4 }))
            val save = async(Dispatchers.IO) { running.save(newer) }
            withTimeoutOrNull(500) { save.await() }
            release.countDown()
            assertTrue(dcUpdate.await())
            save.await()
            val stored = assertNotNull(running.load())
            assertEquals(8L, stored.userId, "the older session came back over the newer save")
            assertContentEquals(ByteArray(256) { 4 }, stored.authKeys[4])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun forgetLoginEndsTheLoginLikeAnEndedSession() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val storage = InMemorySessionStorage()
                val client = TelegramClient(config(cluster, storage))
                client.connect()
                client.login()
                client.registerPushDevice("fcm-token")
                assertNotNull(client.userId)
                val changes = async { client.events.filterIsInstance<ClientEvent.AuthorizationChanged>().first() }
                delay(100)
                assertTrue(client.forgetLogin())
                assertNull(changes.await().userId)
                assertNull(client.userId)
                val saved = assertNotNull(storage.load())
                assertNull(saved.userId)
                assertNull(saved.pushSecret)
                assertFalse(client.forgetLogin(), "nobody is logged in any more")
                client.close()
            }
        }
    }

    @Test
    fun logOutDropsTheSecretAndTheServerChecksTheToken() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val storage = InMemorySessionStorage()
                val client = TelegramClient(config(cluster, storage))
                client.connect()
                val refused = assertFailsWith<RpcException> { client.registerPushDevice("before-login") }
                assertEquals(401, refused.code)
                client.login()
                assertEquals("TOKEN_EMPTY", assertFailsWith<RpcException> { client.registerPushDevice("") }.errorMessage)
                client.registerPushDevice("fcm-token")
                assertNotNull(storage.load()?.pushSecret)
                client.invoke(LogOut)
                assertNull(storage.load()?.pushSecret)
                client.close()
            }
        }
    }

    @Test
    fun version3SessionLoadsWithoutAPushSecret() {
        val w = TlWriter()
        w.writeInt(3)
        w.writeInt(2)
        w.writeBool(true)
        w.writeBareVector(listOf(2 to ByteArray(256))) { writeInt(it.first); writeBytes(it.second) }
        w.writeBareVector(listOf(2)) { writeInt(it) }
        w.writeLong(1234L)
        w.writeBareVector(emptyList<DcAddress>()) { writeInt(it.id) }
        w.writeBareVector(emptyList<Int>()) { writeInt(it) }
        w.writeBareVector(listOf(2 to 1_700_000_000_000L)) { writeInt(it.first); writeLong(it.second) }
        val session = StoredSession.decode(w.toByteArray())
        assertEquals(1234L, session.userId)
        assertEquals(mapOf(2 to 1_700_000_000_000L), session.authKeyCreatedAt)
        assertNull(session.pushSecret)
        assertEquals(session, StoredSession.decode(session.encode()))
    }

    @Test
    fun thePushSecretSurvivesEncoding() {
        val session = StoredSession(homeDcId = 2, testMode = false, pushSecret = secret)
        assertContentEquals(secret, StoredSession.decode(session.encode()).pushSecret)
    }

    private fun config(cluster: FakeCluster, storage: SessionStorage) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        storage = storage,
    )

    private suspend fun TelegramClient.login() {
        val phone = "9996621234"
        val sent = invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings())) as SentCode
        invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
    }
}
