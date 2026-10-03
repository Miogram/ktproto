package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class QrLoginTest {
    private fun test(password: String? = null, block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit) = runBlocking {
        FakeCluster(password = password).use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                    ),
                )
                client.connect()
                block(cluster, client)
                client.close()
            }
        }
    }

    private suspend fun TelegramClient.self(): Long = (invoke(GetUsers(listOf(InputUserSelf))).single() as User).id

    @Test
    fun scannedOnTheSameDc() = test { cluster, client ->
        val events = Channel<QrLogin>(Channel.UNLIMITED)
        val job = launch { client.qrLogin().collect { events.send(it) } }
        val token = assertIs<QrLogin.Token>(events.receive())
        assertEquals("tg://login?token=" + Base64.getUrlEncoder().withoutPadding().encodeToString(token.token), token.url)
        assertContentEquals(cluster.loginTokens().single(), token.token)
        cluster.acceptLoginToken(token.token, userId = 5001, userDc = 2)
        val success = assertIs<QrLogin.Success>(events.receive())
        assertEquals(5001L, (success.authorization.user as User).id)
        job.join()
        assertEquals(5001L, client.userId)
        assertEquals(5001L, client.self())
    }

    @Test
    fun anAccountOnAnotherDcMovesTheHomeDc() = test { cluster, client ->
        val changed = async { client.events.first { it is ClientEvent.HomeDcChanged } }
        val events = Channel<QrLogin>(Channel.UNLIMITED)
        launch { client.qrLogin().collect { events.send(it) } }
        val token = assertIs<QrLogin.Token>(events.receive())
        cluster.acceptLoginToken(token.token, userId = 5002, userDc = 1)
        assertIs<QrLogin.Success>(events.receive())
        assertEquals(ClientEvent.HomeDcChanged(1), changed.await())
        assertEquals(1, client.homeDcId)
        assertEquals(5002L, client.self())
    }

    @Test
    fun expiredTokensAreReplaced() = test { cluster, client ->
        cluster.loginTokenSeconds = 1
        val events = Channel<QrLogin>(Channel.UNLIMITED)
        val job = launch { client.qrLogin().collect { events.send(it) } }
        val first = assertIs<QrLogin.Token>(events.receive())
        val second = assertIs<QrLogin.Token>(events.receive())
        assertNotEquals(first.url, second.url)
        job.cancel()
    }

    @Test
    fun aCloudPasswordIsCheckedAfterTheScan() = test(password = "secret") { cluster, client ->
        val events = Channel<QrLogin>(Channel.UNLIMITED)
        val login = async { runCatching { client.qrLogin().collect { events.send(it) } } }
        val token = assertIs<QrLogin.Token>(events.receive())
        cluster.acceptLoginToken(token.token, userId = 5003, userDc = 1)
        val error = assertIs<RpcException>(login.await().exceptionOrNull())
        assertEquals("SESSION_PASSWORD_NEEDED", error.errorMessage)
        assertEquals(1, client.homeDcId)
        assertFailsWith<RpcException> { client.checkPassword("wrong") }
        client.checkPassword("secret")
        assertEquals(5003L, client.userId)
        assertEquals(5003L, client.self())
    }
}
