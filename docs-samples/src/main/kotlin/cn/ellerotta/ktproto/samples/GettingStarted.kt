package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.ClientEvent
import cn.ellerotta.ktproto.client.EncryptedSessionStorage
import cn.ellerotta.ktproto.client.FilePeerStorage
import cn.ellerotta.ktproto.client.FileSessionStorage
import cn.ellerotta.ktproto.client.FileUpdateStateStorage
import cn.ellerotta.ktproto.client.PeerCache
import cn.ellerotta.ktproto.client.QrLogin
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdateEvent
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.client.checkPassword
import cn.ellerotta.ktproto.client.qrLogin
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.RpcException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import javax.crypto.SecretKey
import kotlin.random.Random

// #region config
fun clientConfig(apiId: Int, apiHash: String, directory: File): ClientConfig = ClientConfig(
    apiId = apiId,
    apiHash = apiHash,
    storage = FileSessionStorage(File(directory, "account.session")),
    appVersion = "1.0",
)
// #endregion config

// #region encrypted-config
fun encryptedClientConfig(apiId: Int, apiHash: String, directory: File, key: SecretKey): ClientConfig = ClientConfig(
    apiId = apiId,
    apiHash = apiHash,
    storage = EncryptedSessionStorage(File(directory, "account.session")) { key },
)
// #endregion encrypted-config

// #region login
suspend fun logIn(
    client: TelegramClient,
    phone: String,
    code: suspend () -> String,
    password: suspend () -> String,
) {
    val config = client.config
    val sent = client.invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings())) as SentCode
    try {
        client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = code()))
    } catch (e: RpcException) {
        // the account has a cloud password (two-step verification)
        if (e.errorMessage != "SESSION_PASSWORD_NEEDED") throw e
        client.checkPassword(password())
    }
}
// #endregion login

// #region qr-login
suspend fun logInWithQr(client: TelegramClient, show: suspend (url: String) -> Unit, password: suspend () -> String) {
    try {
        client.qrLogin().collect { step ->
            if (step is QrLogin.Token) show(step.url) // draw it as a qr code; a new one replaces it
        }
    } catch (e: RpcException) {
        if (e.errorMessage != "SESSION_PASSWORD_NEEDED") throw e
        client.checkPassword(password())
    }
}
// #endregion qr-login

/** connects, logs in when the session has no user yet, says hello in saved messages; returns the user id */
suspend fun firstSteps(
    config: ClientConfig,
    phone: String,
    code: suspend () -> String,
    password: suspend () -> String,
): Long {
    // #region connect
    val client = TelegramClient(config)
    client.connect()
    if (client.userId == null) logIn(client, phone, code, password)
    // #endregion connect

    // #region send-message
    client.invoke(SendMessage(peer = InputPeerSelf, message = "hello from ktproto", randomId = Random.nextLong()))
    // #endregion send-message

    val userId = checkNotNull(client.userId)
    // #region close
    client.close()
    // #endregion close
    return userId
}

// #region receive-updates
class Account(private val client: TelegramClient, directory: File) {
    val updates = UpdatesManager(client, FileUpdateStateStorage(File(directory, "account.updates")))
    val peers = PeerCache(client, FilePeerStorage(File(directory, "account.peers")), updates)
    private var collector: Job? = null

    suspend fun start(scope: CoroutineScope, onMessage: suspend (Message) -> Unit) {
        peers.start() // before updates.start(), so it learns from every update
        collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            updates.events.collect { event ->
                when (event) {
                    is UpdateEvent.Batch -> for (update in event.updates) {
                        val message = (update as? UpdateNewMessage)?.message
                        if (message is Message && !message.out) onMessage(message)
                    }
                    UpdateEvent.Resync -> Unit // telegram cannot say what changed: reload the dialogs
                    is UpdateEvent.ChannelResync -> Unit // reload that channel's history
                }
            }
        }
        updates.start()
    }

    suspend fun reply(message: Message, text: String) {
        val peer = peers.inputPeer(message.peerId) ?: return // null: no usable access hash for it
        client.invoke(SendMessage(peer = peer, message = text, randomId = Random.nextLong()))
    }

    suspend fun close() {
        collector?.cancel()
        updates.close()
        peers.close()
    }
}
// #endregion receive-updates

// #region errors
sealed interface SendResult {
    data object Sent : SendResult
    data class RetryIn(val seconds: Int) : SendResult
    data class Refused(val error: String) : SendResult
}

suspend fun send(client: TelegramClient, peer: TypeInputPeer, text: String): SendResult = try {
    client.invoke(SendMessage(peer = peer, message = text, randomId = Random.nextLong()))
    SendResult.Sent
} catch (e: FloodWaitException) {
    // only waits longer than ClientConfig.floodWaitThresholdSeconds get here
    SendResult.RetryIn(e.seconds)
} catch (e: RpcException) {
    if (e.code != 400) throw e
    SendResult.Refused(e.errorMessage) // PEER_ID_INVALID, MESSAGE_EMPTY, ...
}
// #endregion errors

// #region logged-out
fun CoroutineScope.watchLogout(client: TelegramClient, showLogin: () -> Unit): Job = launch {
    client.events.collect { event ->
        // the session was ended elsewhere: another device, a deleted account
        if (event is ClientEvent.AuthorizationChanged && event.userId == null) showLogin()
    }
}
// #endregion logged-out
