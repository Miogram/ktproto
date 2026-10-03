package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.account.GetPassword
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/** 2fa login against fake dcs that check the srp proof like the real server */
class PasswordTest {
    private fun client(cluster: FakeCluster) = TelegramClient(
        ClientConfig(
            apiId = 12345,
            apiHash = "hash",
            testMode = true,
            dcs = cluster.servers.map { it.address },
            serverKeys = listOf(FakeServerKey.shared.publicKey),
            storage = InMemorySessionStorage(),
            session = SessionConfig(fetchFutureSalts = false),
        ),
    )

    @Test
    fun passwordFinishesTheLogin(): Unit = runBlocking {
        FakeCluster(password = "correct horse пароль", passwordHint = "horse").use { cluster ->
            withTimeout(90_000) {
                val client = client(cluster)
                client.connect()
                val changes = CopyOnWriteArrayList<Long?>()
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    client.events.collect { if (it is ClientEvent.AuthorizationChanged) changes += it.userId }
                }
                val phone = "9996621234"
                val sent = assertIs<SentCode>(client.invoke(SendCode(phone, 12345, "hash", CodeSettings())))
                val needed = assertFailsWith<RpcException> { client.invoke(SignIn(phone, sent.phoneCodeHash, "22222")) }
                assertEquals("SESSION_PASSWORD_NEEDED", needed.errorMessage)
                assertNull(client.userId)
                assertEquals("horse", client.invoke(GetPassword).hint)

                val wrong = assertFailsWith<RpcException> { client.checkPassword("wrong") }
                assertEquals("PASSWORD_HASH_INVALID", wrong.errorMessage)

                val user = assertIs<User>(assertIs<Authorization>(client.checkPassword("correct horse пароль")).user)
                assertEquals(user.id, client.userId)
                assertEquals(user.id, (client.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
                // the 401 SESSION_PASSWORD_NEEDED of the sign in is a step of the login, not a logout
                withTimeout(5_000) { while (changes.isEmpty()) delay(20) }
                delay(300)
                assertEquals(listOf<Long?>(user.id), changes.toList())
                watcher.cancel()
                client.close()
            }
        }
    }

    @Test
    fun accountsWithoutPasswordAreRejectedLocally(): Unit = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(60_000) {
                val client = client(cluster)
                client.connect()
                assertFailsWith<PasswordAlgorithmException> { client.checkPassword("anything") }
                client.close()
            }
        }
    }
}
