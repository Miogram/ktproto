package cn.ellerotta.ktproto.samples

import android.app.Application
import android.content.Context
import cn.ellerotta.ktproto.android.androidClientConfig
import cn.ellerotta.ktproto.android.androidPeerStorage
import cn.ellerotta.ktproto.android.androidSecretChatStorage
import cn.ellerotta.ktproto.android.androidSessionStorage
import cn.ellerotta.ktproto.android.androidUpdateStateStorage
import cn.ellerotta.ktproto.android.watchNetwork
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.PeerCache
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.client.secret.SecretChatEvent
import cn.ellerotta.ktproto.client.secret.SecretChats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// #region android-config
fun androidClient(context: Context, apiId: Int, apiHash: String): TelegramClient =
    TelegramClient(androidClientConfig(context, apiId, apiHash))
// #endregion android-config

// #region android-migrate
fun migratingConfig(context: Context, apiId: Int, apiHash: String): ClientConfig =
    androidClientConfig(context, apiId, apiHash).copy(
        // an app that kept its sessions in plain files before: encrypt them on the first load
        storage = androidSessionStorage(context, migratePlaintext = true),
    )
// #endregion android-migrate

// #region android-telegram
class Telegram(private val context: Context, apiId: Int, apiHash: String, account: String = "default") {
    val client = TelegramClient(androidClientConfig(context, apiId, apiHash, sessionName = account))
    val updates = UpdatesManager(client, androidUpdateStateStorage(context, account))
    val peers = PeerCache(client, androidPeerStorage(context, account), updates)
    val secretChats = SecretChats(client, androidSecretChatStorage(context, account)) { event -> store(event) }
    private var network: AutoCloseable? = null

    suspend fun start() {
        client.connect()
        network = client.watchNetwork(context) // reconnect at once when wifi or mobile data takes over
        peers.start()
        secretChats.start(updates)
        updates.start()
    }

    suspend fun close() {
        network?.close()
        secretChats.close()
        updates.close()
        peers.close()
        client.close()
    }

    private fun store(event: SecretChatEvent) {
        // write it to the app's database before returning
        println(event)
    }
}
// #endregion android-telegram

// #region android-application
class SampleApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var telegram: Telegram

    override fun onCreate() {
        super.onCreate()
        telegram = Telegram(this, apiId = API_ID, apiHash = API_HASH)
        scope.launch { telegram.start() }
    }

    private companion object {
        // from https://my.telegram.org, e.g. through BuildConfig fields; never in the repository
        const val API_ID = 0
        const val API_HASH = ""
    }
}
// #endregion android-application
