package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** test number on dc 2 and its code; the fake makes it user 2234 */
const val PHONE = "9996621234"
const val CODE = "22222"
const val USER_ID = 2234L

/** [this] pointed at the fake dcs of [cluster] */
fun ClientConfig.onFake(cluster: FakeCluster): ClientConfig = copy(
    testMode = true,
    dcs = cluster.servers.map { it.address },
    serverKeys = listOf(FakeServerKey.shared.publicKey),
    session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
)

fun fakeConfig(cluster: FakeCluster): ClientConfig = ClientConfig(apiId = 12345, apiHash = "hash").onFake(cluster)

/** runs [block] against a fresh cluster within [timeoutMillis] */
fun onCluster(
    cluster: () -> FakeCluster = { FakeCluster() },
    timeoutMillis: Long = 90_000,
    block: suspend CoroutineScope.(FakeCluster) -> Unit,
): Unit = runBlocking {
    cluster().use { fake -> withTimeout(timeoutMillis) { block(fake) } }
}

/** a client logged in as [PHONE], closed after [block] */
suspend fun loggedIn(cluster: FakeCluster, block: suspend (TelegramClient) -> Unit) {
    val client = TelegramClient(fakeConfig(cluster))
    client.connect()
    logIn(client, PHONE, code = { CODE }, password = { error("no password expected") })
    try {
        block(client)
    } finally {
        client.close()
    }
}
