package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.ExportLoginToken
import cn.ellerotta.ktproto.api.functions.auth.ImportLoginToken
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.UpdateLoginToken
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UpdatesCombined
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.LoginToken
import cn.ellerotta.ktproto.api.types.auth.LoginTokenMigrateTo
import cn.ellerotta.ktproto.api.types.auth.LoginTokenSuccess
import cn.ellerotta.ktproto.api.types.auth.TypeLoginToken
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MigrateException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64

/** what [qrLogin] reports */
public sealed interface QrLogin {
    /** show [url] as a qr code; at [expires] (unix seconds) a new [Token] replaces it */
    public class Token(public val url: String, public val token: ByteArray, public val expires: Int) : QrLogin

    /** the user is logged in */
    public class Success(public val authorization: Authorization) : QrLogin
}

/**
 * logs in by qr code: shows `tg://login?token=...` tokens from `auth.exportLoginToken`, renewed
 * when they expire, until another logged in app accepts one (telegram pushes `updateLoginToken`).
 * a token accepted for an account on another dc (`auth.loginTokenMigrateTo`) is imported there with
 * `auth.importLoginToken`, and the home dc moves there once that dc answered. the flow ends with [QrLogin.Success]
 *
 * an account with a cloud password fails with `SESSION_PASSWORD_NEEDED`; finish with
 * [checkPassword], which then runs on the right dc
 *
 * see https://core.telegram.org/api/qr-login
 */
public fun TelegramClient.qrLogin(exceptIds: List<Long> = emptyList()): Flow<QrLogin> = channelFlow {
    val scanned = Channel<Unit>(Channel.CONFLATED)
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        updates().collect { if (it.carriesLoginToken()) scanned.trySend(Unit) }
    }
    try {
        var answer: TypeLoginToken = invoke(ExportLoginToken(config.apiId, config.apiHash, exceptIds))
        while (true) {
            when (val current = answer) {
                is LoginToken -> {
                    send(QrLogin.Token(loginTokenUrl(current.token), current.token, current.expires))
                    val left = current.expires * 1000L - System.currentTimeMillis()
                    withTimeoutOrNull(left.coerceIn(MIN_WAIT, MAX_WAIT)) { scanned.receive() }
                    answer = invoke(ExportLoginToken(config.apiId, config.apiHash, exceptIds))
                }
                is LoginTokenMigrateTo -> {
                    // the home dc moves once the named dc answered, so one that cannot be reached is not stored
                    answer = try {
                        invokeOn(current.dcId, ImportLoginToken(current.token))
                    } catch (e: RpcException) {
                        // SESSION_PASSWORD_NEEDED: checkPassword goes on there. a flood wait the client
                        // made itself for the rest of an earlier one never reached the dc
                        if (e !is MigrateException && !(e is FloodWaitException && e.local)) setHomeDc(current.dcId)
                        throw e
                    }
                    setHomeDc(current.dcId)
                    if (answer is LoginTokenMigrateTo) throw MtProtoException("login token migrated twice")
                }
                is LoginTokenSuccess -> {
                    val authorization = current.authorization as? Authorization
                        ?: throw MtProtoException("qr login needs a sign up, which only the phone flow supports")
                    authorized(homeDcId, authorization)
                    send(QrLogin.Success(authorization))
                    return@channelFlow
                }
            }
        }
    } finally {
        watcher.cancel()
    }
}

/** the `tg://login` link telegram apps scan, the token in unpadded base64url */
public fun loginTokenUrl(token: ByteArray): String = "tg://login?token=" + Base64.getUrlEncoder().withoutPadding().encodeToString(token)

private fun TypeUpdates.carriesLoginToken(): Boolean = when (this) {
    is UpdateShort -> update is UpdateLoginToken
    is Updates -> updates.any { it is UpdateLoginToken }
    is UpdatesCombined -> updates.any { it is UpdateLoginToken }
    else -> false
}

private const val MIN_WAIT = 1_000L
private const val MAX_WAIT = 60_000L
