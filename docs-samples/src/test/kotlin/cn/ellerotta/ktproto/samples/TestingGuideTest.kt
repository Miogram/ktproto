package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.contacts.ResolveUsername
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.contacts.ResolvedPeer
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdateEvent
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.client.checkPassword
import cn.ellerotta.ktproto.client.secret.SecretChatEvent
import cn.ellerotta.ktproto.client.secret.SecretChatState
import cn.ellerotta.ktproto.client.secret.SecretChats
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// #region testing-config
fun configFor(cluster: FakeCluster): ClientConfig = ClientConfig(
    apiId = 12345,
    apiHash = "hash",
    testMode = true,
    dcs = cluster.servers.map { it.address }, // loopback ports of the fake dcs
    serverKeys = listOf(FakeServerKey.shared.publicKey),
)
// #endregion testing-config

// #region testing-setup
class LoginTest {
    private val cluster = FakeCluster() // two fake dcs

    @AfterTest
    fun stop() = cluster.close()

    @Test
    fun logsIn() = runBlocking {
        withTimeout(60_000) {
            val client = TelegramClient(configFor(cluster))
            client.connect()
            // test numbers 99966XYYYY live on dc X and log in with the code XXXXX
            val phone = "9996621234"
            val sent = client.invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
            client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))

            val me = client.invoke(GetUsers(listOf(InputUserSelf))).single() as User
            assertEquals(client.userId, me.id)
            client.close()
        }
    }
}
// #endregion testing-setup

class TestingGuideTest {
    @Test
    fun answersAMethodTheFakeDoesNotKnow() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            // #region testing-rpc
            cluster.dc(2).rpc.on(ResolveUsername.CONSTRUCTOR_ID) { request ->
                val call = ResolveUsername.decode(request)
                if (call.username != "ktproto") return@on FakeAnswer.Error(400, "USERNAME_NOT_OCCUPIED")
                val user = User(id = 777, accessHash = 42, firstName = "ktproto", username = "ktproto")
                FakeAnswer.Result(ResolvedPeer(peer = PeerUser(777), chats = emptyList(), users = listOf(user)))
            }
            // #endregion testing-rpc
            assertEquals(PeerUser(777), client.invoke(ResolveUsername(username = "ktproto")).peer)
            val error = assertFailsWith<RpcException> { client.invoke(ResolveUsername(username = "nobody")) }
            assertEquals("USERNAME_NOT_OCCUPIED", error.errorMessage)
        }
    }

    @Test
    fun receivesPushedAndMissedMessages() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            // #region testing-push
            val updates = UpdatesManager(client)
            val texts = Channel<String>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                updates.events.filterIsInstance<UpdateEvent.Batch>().collect { batch ->
                    for (update in batch.updates) {
                        val message = (update as? UpdateNewMessage)?.message as? Message ?: continue
                        texts.send(message.message)
                    }
                }
            }
            updates.start()
            updates.state.first { it != null } // caught up

            cluster.updates.message(fromId = 4242, text = "pushed")
            cluster.updates.message(fromId = 4242, text = "missed", push = false) // makes a gap
            cluster.updates.message(fromId = 4242, text = "after the gap")
            assertEquals(listOf("pushed", "missed", "after the gap"), List(3) { texts.receive() })
            // #endregion testing-push
            collector.cancel()
            updates.close()
        }
    }

    @Test
    fun chatsWithASimulatedSecretPeer() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            // #region testing-secret
            val texts = Channel<String>(Channel.UNLIMITED)
            val chats = SecretChats(client) { event ->
                if (event is SecretChatEvent.NewMessage) texts.send(event.message.message)
            }
            val updates = UpdatesManager(client)
            chats.start(updates)
            updates.start()
            updates.state.first { it != null } // caught up

            val peer = cluster.secretChats.peer(userId = 9_000) // another account, simulated
            peer.autoAccept = true
            val chat = chats.request(InputUser(9_000, 0))
            chats.chats.first { list -> list.any { it.id == chat.id && it.state == SecretChatState.Ready } }
            chats.sendText(chat.id, "ping")
            assertEquals("ping", peer.next().text)
            peer.sendText(chat.id, "pong")
            assertEquals("pong", texts.receive())
            // #endregion testing-secret
            chats.close()
            updates.close()
        }
    }

    @Test
    fun logsInWithACloudPassword() = runBlocking {
        // #region testing-password
        FakeCluster(password = "hunter2").use { cluster ->
            val client = TelegramClient(configFor(cluster))
            client.connect()
            val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
            val error = assertFailsWith<RpcException> {
                client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
            }
            assertEquals("SESSION_PASSWORD_NEEDED", error.errorMessage)
            client.checkPassword("hunter2")
            assertEquals(2234L, client.userId)
            client.close()
        }
        // #endregion testing-password
    }
}
