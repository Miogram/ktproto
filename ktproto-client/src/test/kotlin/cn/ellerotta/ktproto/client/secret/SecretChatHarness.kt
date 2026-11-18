package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeSecretPeer
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.assertEquals

/** one logged in account with its updates manager, secret chats and the events they reported */
internal class Side(
    val cluster: FakeCluster,
    val client: TelegramClient,
    val userId: Long,
    var manager: UpdatesManager,
    val storage: SecretChatStorage,
) {
    val events = Channel<SecretChatEvent>(Channel.UNLIMITED)

    /** runs before an event is recorded, as the app's storing would; it may throw or never return */
    @Volatile var beforeEvent: suspend (SecretChatEvent) -> Unit = {}

    var chats: SecretChats = newChats()

    private fun newChats() = SecretChats(client, storage) { event ->
        beforeEvent(event)
        events.send(event)
    }

    fun input(): InputUser = InputUser(userId, userId * 7)

    suspend fun start() {
        chats.start(manager)
        manager.start()
        withTimeout(10_000) { manager.state.first { it != null } }
    }

    /** a fresh [SecretChats] over the same storage, as after a restart of the app */
    suspend fun restart() {
        stop()
        manager = UpdatesManager(client, gapTimeoutMillis = 200)
        chats = newChats()
        start()
    }

    suspend fun stop() {
        manager.close()
        chats.close()
    }

    /** the next event of type [T] that passes [filter]; others are skipped */
    suspend inline fun <reified T : SecretChatEvent> await(crossinline filter: (T) -> Boolean = { true }): T = withTimeout(20_000) {
        var event = events.receive()
        while (event !is T || !filter(event)) event = events.receive()
        event
    }

    /** the texts of the next [count] new messages */
    suspend fun texts(count: Int): List<String> = List(count) { await<SecretChatEvent.NewMessage>().message.message }

    /** events of the next [millis] */
    suspend fun drain(millis: Long = 800): List<SecretChatEvent> {
        val out = mutableListOf<SecretChatEvent>()
        withTimeoutOrNull(millis) { while (true) out += events.receive() }
        return out
    }

    /** waits until chat [chatId] is in [state] */
    suspend fun awaitState(chatId: Int, state: SecretChatState): SecretChat =
        withTimeout(20_000) { chats.chats.first { list -> list.any { it.id == chatId && it.state == state } }.first { it.id == chatId } }
}

internal fun config(cluster: FakeCluster) = ClientConfig(
    apiId = 12345,
    apiHash = "hash",
    testMode = true,
    dcs = cluster.servers.map { it.address },
    serverKeys = listOf(FakeServerKey.shared.publicKey),
    session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
)

/** logs in as `99966` + [phoneTail] on dc 2; the fake makes that user `phoneTail % 10000 + 1000` */
internal suspend fun CoroutineScope.side(cluster: FakeCluster, phoneTail: String, storage: SecretChatStorage = InMemorySecretChatStorage()): Side {
    val client = TelegramClient(config(cluster))
    client.connect()
    val phone = "99966$phoneTail"
    val sent = client.invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
    client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
    val side = Side(cluster, client, phone.takeLast(4).toLong() + 1000, UpdatesManager(client, gapTimeoutMillis = 200), storage)
    side.start()
    return side
}

/** two accounts with a ready chat that [Pair.first] asked for, both sides past the layer notifications */
internal suspend fun readyChat(alice: Side, bob: Side): Int {
    val requested = alice.chats.request(bob.input())
    assertEquals(SecretChatState.Waiting, requested.state)
    bob.await<SecretChatEvent.ChatChanged> { it.chat.id == requested.id && it.chat.state == SecretChatState.Requested }
    bob.chats.accept(requested.id)
    alice.awaitState(requested.id, SecretChatState.Ready)
    // both sides announce layer 144 right after the key exchange
    withTimeout(20_000) {
        alice.chats.chats.first { list -> list.any { it.id == requested.id && it.peerLayer == 144 } }
        bob.chats.chats.first { list -> list.any { it.id == requested.id && it.peerLayer == 144 } }
    }
    return requested.id
}

/** runs [block] with two logged in accounts, alice (user 3234) and bob (user 6678) */
internal fun twoClients(
    aliceStorage: SecretChatStorage = InMemorySecretChatStorage(),
    block: suspend CoroutineScope.(FakeCluster, Side, Side) -> Unit,
) = runBlocking {
    FakeCluster().use { cluster ->
        withTimeout(120_000) {
            val alice = side(cluster, "22234", aliceStorage)
            val bob = side(cluster, "25678")
            block(cluster, alice, bob)
            delay(50)
            alice.stop()
            bob.stop()
            alice.client.close()
            bob.client.close()
        }
    }
}

/** the simulated other party of [oneClient] */
internal const val PEER_ID = 9_000L

/** runs [block] with one logged in account, alice (user 3234), and a simulated peer */
internal fun oneClient(storage: SecretChatStorage = InMemorySecretChatStorage(), block: suspend CoroutineScope.(FakeCluster, Side, FakeSecretPeer) -> Unit) = runBlocking {
    FakeCluster().use { cluster ->
        withTimeout(120_000) {
            val alice = side(cluster, "22234", storage)
            block(cluster, alice, cluster.secretChats.peer(PEER_ID))
            delay(50)
            alice.stop()
            alice.client.close()
        }
    }
}

/** a ready chat [peer] asked for, both sides past the layer notifications */
internal suspend fun fromPeer(alice: Side, peer: FakeSecretPeer): Int {
    val id = peer.requestChat(alice.userId)
    alice.await<SecretChatEvent.ChatChanged> { it.chat.id == id && it.chat.state == SecretChatState.Requested }
    alice.chats.accept(id)
    peer.awaitReady(id)
    withTimeout(10_000) { while (alice.chats.chat(id)!!.peerLayer != 144 || peer.peerLayer(id) != 144) delay(10) }
    return id
}

/** waits until chat [id] is discarded here and on the server */
internal suspend fun awaitDiscarded(alice: Side, peer: FakeSecretPeer, id: Int) {
    alice.await<SecretChatEvent.ChatDiscarded> { it.chatId == id }
    assertEquals(SecretChatState.Discarded, alice.chats.chat(id)!!.state)
    withTimeout(10_000) { while (!peer.isDiscarded(id)) delay(10) }
}
