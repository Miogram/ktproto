package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.communities.GetJoinedCommunities
import cn.ellerotta.ktproto.api.functions.messages.GetDialogs
import cn.ellerotta.ktproto.api.functions.messages.GetHistory
import cn.ellerotta.ktproto.api.functions.messages.ImportChatInvite
import cn.ellerotta.ktproto.api.types.ChatPhotoEmpty
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.Community
import cn.ellerotta.ktproto.api.types.CommunityForbidden
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputPeerChannel
import cn.ellerotta.ktproto.api.types.InputPeerEmpty
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputPeerUserFromMessage
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.InputUserFromMessage
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.messages.Chats
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStoreException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PeerCacheTest {
    private fun config(cluster: FakeCluster, storage: SessionStorage = InMemorySessionStorage()) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        storage = storage,
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private fun test(block: suspend (FakeCluster) -> Unit) = runBlocking {
        FakeCluster().use { cluster -> withTimeout(90_000) { block(cluster) } }
    }

    private suspend fun loggedIn(cluster: FakeCluster, storage: SessionStorage = InMemorySessionStorage(), phone: String = "9996621234"): TelegramClient {
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val sent = client.invoke(SendCode(phone, client.config.apiId, client.config.apiHash, CodeSettings())) as SentCode
        client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
        return client
    }

    private suspend fun TelegramClient.dialogs() {
        invoke(GetDialogs(offsetDate = 0, offsetId = 0, offsetPeer = InputPeerEmpty, limit = 100, hash = 0))
    }

    private suspend fun TelegramClient.history(peer: TypeInputPeer): Messages =
        invoke(GetHistory(peer, offsetId = 0, offsetDate = 0, addOffset = 0, limit = 10, maxId = 0, minId = 0, hash = 0)) as Messages

    private suspend fun <T : Any> eventually(value: () -> T?): T = withTimeout(10_000) {
        var result = value()
        while (result == null) {
            delay(10)
            result = value()
        }
        result
    }

    private fun Messages.texts() = messages.map { (it as Message).message }

    private fun tempFile(): File = Files.createTempDirectory("peers").toFile().resolve("default.peers")

    @Test
    fun dialogsGiveUsablePeers() = test { cluster ->
        cluster.updates.message(501, "hi", push = false)
        cluster.updates.channelMessage(100, "post", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client).also { it.start() }
        assertNull(peers.inputPeer(PeerUser(501)))

        client.dialogs()
        val user = peers.inputPeer(PeerUser(501))
        assertEquals(InputPeerUser(501, 501 * 3), user)
        assertEquals(InputPeerChannel(100, 100 * 11), peers.inputPeer(PeerChannel(100)))
        assertEquals(InputChannel(100, 100 * 11), peers.inputChannel(100))
        assertEquals(InputPeerSelf, peers.inputPeer(PeerUser(client.userId!!)))
        assertEquals(user, peers.inputPeerByUsername("@User501"))
        assertEquals(InputUser(501, 501 * 3), peers.inputUserByPhone("+44 70000 501"))
        assertNull(peers.inputPeer(PeerUser(999)))
        assertEquals(listOf("hi"), client.history(user!!).texts())
        peers.close()
        client.close()
    }

    @Test
    fun aMinUserKeepsTheFullHashAndIsReachedThroughItsMessage() = test { cluster ->
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client).also { it.start() }
        client.dialogs()
        cluster.updates.groupMessage(300, 501, "a known member")
        val seen = cluster.updates.groupMessage(300, 502, "a stranger")

        val stranger = eventually { peers.inputPeer(PeerUser(502)) }
        val group = InputPeerChannel(300, 300 * 11)
        assertEquals(InputPeerUserFromMessage(group, seen.id, 502), stranger)
        assertEquals(InputUserFromMessage(group, seen.id, 502), peers.inputUser(502))
        // the min push of 501 came first and must not have replaced the hash from the dialogs
        assertEquals(InputPeerUser(501, 501 * 3), peers.inputPeer(PeerUser(501)))
        client.history(stranger)
        val error = assertFailsWith<RpcException> { client.history(InputPeerUser(502, cluster.updates.minUser(502).accessHash!!)) }
        assertEquals("PEER_ID_INVALID", error.errorMessage)
        peers.close()
        client.close()
    }

    @Test
    fun aMinUserMentionedByNameIsReachedThroughTheMentionItsPhotoByItsMinHash() = test { cluster ->
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client).also { it.start() }
        client.dialogs()
        val seen = cluster.updates.groupMessage(300, 502, "ask carol", mentions = listOf(503))

        val group = InputPeerChannel(300, 300 * 11)
        val carol = eventually { peers.inputPeer(PeerUser(503)) }
        assertEquals(InputPeerUserFromMessage(group, seen.id, 503), carol)
        assertEquals(InputUserFromMessage(group, seen.id, 503), peers.inputUser(503))
        client.history(carol)
        // a profile photo takes the min access hash, everything else the message
        assertEquals(InputPeerUser(503, cluster.updates.minUser(503).accessHash!!), peers.photoPeer(PeerUser(503)))
        assertEquals(InputPeerUser(502, cluster.updates.minUser(502).accessHash!!), peers.photoPeer(PeerUser(502)))
        assertEquals(InputPeerUser(501, 501 * 3), peers.photoPeer(PeerUser(501)))
        assertEquals(InputPeerSelf, peers.photoPeer(PeerUser(client.userId!!)))
        assertEquals(group, peers.photoPeer(PeerChannel(300)))
        assertNull(peers.photoPeer(PeerUser(999)))
        peers.close()
        client.close()
    }

    @Test
    fun savedPeersComeBackAfterARestart() = test { cluster ->
        val session = InMemorySessionStorage()
        val file = tempFile()
        cluster.updates.message(501, "hi", push = false)
        val first = loggedIn(cluster, session)
        val peers = PeerCache(first, FilePeerStorage(file)).also { it.start() }
        first.dialogs()
        val seen = cluster.updates.groupMessage(300, 502, "a stranger")
        eventually { peers.inputPeer(PeerUser(502)) }
        peers.close()
        first.close()

        val second = TelegramClient(config(cluster, session))
        val restored = PeerCache(second, FilePeerStorage(file)).also { it.start() }
        // known before the first request, e.g. to open a chat offline
        assertEquals(InputPeerUser(501, 501 * 3), restored.inputPeer(PeerUser(501)))
        val group = InputPeerChannel(300, 300 * 11)
        assertEquals(InputPeerUserFromMessage(group, seen.id, 502), restored.inputPeer(PeerUser(502)))
        second.connect()
        assertEquals(listOf("hi"), second.history(restored.inputPeer(PeerUser(501))!!).texts())
        second.history(restored.inputPeer(PeerUser(502))!!)
        restored.close()
        second.close()

        // another account on the same file sees none of it
        val other = loggedIn(cluster, phone = "9996621235")
        val foreign = PeerCache(other, FilePeerStorage(file)).also { it.start() }
        assertNull(foreign.inputPeer(PeerUser(501)))
        foreign.close()
        other.close()
    }

    @Test
    fun peersAFullDiskDidNotTakeAreSavedOnceItDoes() = test { cluster ->
        // journal 0279: a refused save ended the cache's saving, and the app with it
        val full = AtomicBoolean(true)
        val refused = AtomicInteger()
        val kept = InMemoryPeerStorage()
        val storage = object : PeerStorage by kept {
            override suspend fun save(bytes: ByteArray) {
                if (full.get()) {
                    refused.incrementAndGet()
                    throw IOException("No space left on device")
                }
                kept.save(bytes)
            }
        }
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client, storage).also { it.start() }
        client.dialogs()
        // tried again by itself
        eventually { refused.get().takeIf { it >= 2 } }
        assertEquals(InputPeerUser(501, 501 * 3), peers.inputPeer(PeerUser(501)), "known all the same")
        assertNull(kept.load())
        full.set(false)
        withTimeout(20_000) { while (kept.load() == null) delay(50) }
        peers.close()
        val restored = PeerCache(client, storage).also { it.start() }
        assertEquals(InputPeerUser(501, 501 * 3), restored.inputPeer(PeerUser(501)))
        // a close with peers the disk refuses still ends
        full.set(true)
        cluster.updates.message(502, "you", push = false)
        client.dialogs()
        restored.close()
        client.close()
    }

    @Test
    fun encryptedPeersNeedTheirKey() = test { cluster ->
        val file = tempFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client, EncryptedPeerStorage(file) { key }).also { it.start() }
        client.dialogs()
        peers.close()
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("user501" in text || "4470000501" in text, "usernames and phones must not be stored in the clear")

        val restored = PeerCache(client, EncryptedPeerStorage(file) { key }).also { it.start() }
        assertEquals(InputPeerUser(501, 501 * 3), restored.inputPeer(PeerUser(501)))
        restored.close()
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val lost = PeerCache(client, EncryptedPeerStorage(file) { otherKey }).also { it.start() }
        assertNull(lost.inputPeer(PeerUser(501)))
        lost.close()
        client.close()
    }

    @Test
    fun aFormatOnePeerFileIsReadAndSealedAgain(): Unit = runBlocking {
        val file = tempFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val bytes = ByteArray(300_000) { (it * 7).toByte() }
        file.writeBytes(GcmEnvelope(file.name) { key }.sealDirect(bytes))
        var uses = 0
        val storage = EncryptedPeerStorage(file) { uses++; key }
        assertContentEquals(bytes, storage.load())
        assertEquals(2, file.readBytes()[4].toInt())
        storage.save(bytes.copyOf(1000))
        assertEquals(2, uses, "the old file, then one wrap; the save uses the file key")
        assertContentEquals(bytes.copyOf(1000), EncryptedPeerStorage(file) { key }.load())
    }

    @Test
    fun aKeyStoreThatFailsNowLeavesThePeersForTheNextStart() = test { cluster ->
        val file = tempFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client, EncryptedPeerStorage(file) { key }).also { it.start() }
        client.dialogs()
        peers.close()
        val stored = file.readBytes()

        // before, the cache started empty and its next save replaced the peers
        var busy = true
        val restarted = PeerCache(client, EncryptedPeerStorage(file) { if (busy) throw KeyStoreException("keystore busy") else key })
        assertFailsWith<KeyStoreException> { restarted.start() }
        assertContentEquals(stored, file.readBytes())
        busy = false
        restarted.start()
        assertEquals(InputPeerUser(501, 501 * 3), restarted.inputPeer(PeerUser(501)))
        restarted.close()
        client.close()
    }

    @Test
    fun logOutClearsThePeersAndTheirFile() = test { cluster ->
        val file = tempFile()
        cluster.updates.message(501, "hi", push = false)
        val client = loggedIn(cluster)
        val peers = PeerCache(client, FilePeerStorage(file)).also { it.start() }
        client.dialogs()
        eventually { file.takeIf { it.exists() } }

        client.invoke(LogOut)
        eventually { if (peers.inputPeer(PeerUser(501)) == null) Unit else null }
        eventually { if (file.exists()) null else Unit }
        assertNull(peers.inputPeerByUsername("user501"))

        // closing must not write the old account back
        peers.close()
        assertFalse(file.exists())
        client.close()
    }

    @Test
    fun updatesFillThePeers() = test { cluster ->
        val client = loggedIn(cluster)
        val manager = UpdatesManager(client, gapTimeoutMillis = 300)
        val peers = PeerCache(client, updates = manager).also { it.start() }
        manager.start()
        withTimeout(10_000) { manager.state.first { it != null } }

        cluster.updates.message(601, "container", container = true)
        assertEquals(InputPeerUser(601, 601 * 3), eventually { peers.inputPeer(PeerUser(601)) })
        cluster.updates.channelMessage(700, "post")
        assertEquals(InputPeerChannel(700, 700 * 11), eventually { peers.inputPeer(PeerChannel(700)) })
        // a gap: the user comes with the difference
        cluster.updates.message(602, "lost", push = false)
        cluster.updates.tooLong()
        assertEquals(InputPeerUser(602, 602 * 3), eventually { peers.inputPeer(PeerUser(602)) })
        assertTrue(cluster.updates.differenceRequests.isNotEmpty())
        manager.close()
        peers.close()
        client.close()
    }

    @Test
    fun communitiesAndJoinedChatsGiveUsablePeers() = test { cluster ->
        cluster.servers.forEach { server ->
            server.rpc.on(GetJoinedCommunities.CONSTRUCTOR_ID) {
                FakeAnswer.Result(Chats(listOf(Community(id = 800, accessHash = 88, title = "Community", photo = ChatPhotoEmpty, date = 0), CommunityForbidden(id = 801, accessHash = 81, title = "Gone"))))
            }
        }
        cluster.updates.megagroup(300)
        cluster.updates.invites["join"] = 300
        val client = loggedIn(cluster)
        val peers = PeerCache(client).also { it.start() }

        client.invoke(GetJoinedCommunities)
        // communities are addressed like channels (communities.*, inputNotifyCommunity take an InputChannel)
        assertEquals(InputChannel(800, 88), peers.inputChannel(800))
        assertEquals(InputChannel(801, 81), peers.inputChannel(801))
        // a join answers messages.chatInviteJoinResultOk with the updates that bring the group
        client.invoke(ImportChatInvite("join"))
        assertEquals(InputPeerChannel(300, 300 * 11), peers.inputPeer(PeerChannel(300)))
        peers.close()
        client.close()
    }

    @Test
    fun theCacheKeepsFiftyThousandUsersUsedLast() = test { cluster ->
        val client = loggedIn(cluster)
        val peers = PeerCache(client)
        peers.remember(listOf(User(id = 1, accessHash = 11, username = "first"), User(id = 2, accessHash = 22, username = "second")), emptyList())
        // the second is used again, so the first is the one used longest ago
        assertEquals(InputUser(2, 22), peers.inputUser(2))
        peers.remember(List(49_999) { User(id = 100L + it, accessHash = 7) }, emptyList())
        assertNull(peers.inputUser(1))
        assertNull(peers.inputPeerByUsername("first"))
        assertEquals(InputUser(2, 22), peers.inputUser(2))
        assertEquals(InputUser(100, 7), peers.inputUser(100))
        client.close()
    }
}
