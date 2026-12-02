package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.functions.messages.GetHistory
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.jupiter.api.io.TempDir
import java.io.File
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GettingStartedTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun logsInOnceAndResumesTheStoredSession() = onCluster { cluster ->
        val config = clientConfig(12345, "hash", directory).onFake(cluster)
        assertEquals(USER_ID, firstSteps(config, PHONE, code = { CODE }, password = { error("no password") }))
        assertTrue(File(directory, "account.session").exists())
        // the second start finds the session: no code asked for
        assertEquals(USER_ID, firstSteps(config, PHONE, code = { error("no login expected") }, password = { error("no password") }))
    }

    @Test
    fun aCloudPasswordFinishesTheLogin() = onCluster({ FakeCluster(password = "hunter2") }) { cluster ->
        val config = clientConfig(12345, "hash", directory).onFake(cluster)
        assertEquals(USER_ID, firstSteps(config, PHONE, code = { CODE }, password = { "hunter2" }))
    }

    @Test
    fun theEncryptedSessionIsSealedAndResumes() = onCluster { cluster ->
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val config = encryptedClientConfig(12345, "hash", directory, key).onFake(cluster)
        assertEquals(USER_ID, firstSteps(config, PHONE, code = { CODE }, password = { error("no password") }))
        assertContentEquals("KTPE".encodeToByteArray(), File(directory, "account.session").readBytes().copyOf(4))
        assertEquals(USER_ID, firstSteps(config, PHONE, code = { error("no login expected") }, password = { error("no password") }))
    }

    @Test
    fun aScannedQrCodeLogsIn() = onCluster { cluster ->
        val client = TelegramClient(fakeConfig(cluster))
        client.connect()
        val urls = mutableListOf<String>()
        logInWithQr(client, show = { url ->
            urls += url
            launch { cluster.acceptLoginToken(cluster.loginTokens().last(), userId = 5001, userDc = 2) }
        }, password = { error("no password") })
        assertTrue(urls.single().startsWith("tg://login?token="))
        assertEquals(5001L, client.userId)
        client.close()
    }

    @Test
    fun incomingMessagesAreAnsweredThroughThePeerCache() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val account = Account(client, directory)
            val received = Channel<String>(Channel.UNLIMITED)
            account.start(this) { message ->
                account.reply(message, "echo: ${message.message}")
                received.send(message.message)
            }
            account.updates.state.first { it != null } // caught up: later messages are new ones
            cluster.updates.message(fromId = 4242, text = "hi")
            assertEquals("hi", received.receive())
            // the fake accepts only the access hash it handed out, so the reply proves the cached peer
            val history = assertIs<Messages>(client.invoke(GetHistory(InputPeerUser(4242, 4242 * 3), 0, 0, 0, 10, 0, 0, 0)))
            assertTrue(history.messages.any { (it as? Message)?.message == "echo: hi" })
            account.close()
            assertTrue(File(directory, "account.peers").exists())
        }
    }

    @Test
    fun errorsAreTyped() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            assertEquals(SendResult.Sent, send(client, InputPeerSelf, "first"))
            val rpc = cluster.dc(2).rpc
            rpc.on(SendMessage.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "PEER_ID_INVALID") }
            assertEquals(SendResult.Refused("PEER_ID_INVALID"), send(client, InputPeerSelf, "second"))
            rpc.on(SendMessage.CONSTRUCTOR_ID) { FakeAnswer.Error(420, "FLOOD_WAIT_600") }
            assertEquals(SendResult.RetryIn(600), send(client, InputPeerSelf, "third"))
        }
    }

    @Test
    fun aSessionEndedElsewhereShowsTheLogin() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val shown = CompletableDeferred<Unit>()
            val watcher = watchLogout(client) { shown.complete(Unit) }
            yield() // let the watcher subscribe
            cluster.revokeAuthorization(USER_ID)
            assertEquals(401, assertFailsWith<RpcException> { client.invoke(GetUsers(listOf(InputUserSelf))) }.code)
            shown.await()
            assertNull(client.userId)
            watcher.cancel()
        }
    }
}
