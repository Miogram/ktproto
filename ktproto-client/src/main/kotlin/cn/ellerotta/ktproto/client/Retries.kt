package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.TransportErrorException
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean

/**
 * waits before retrying a file part that failed with [e] and returns the failures counted so
 * far, or rethrows [e] when it is not transient or [retries] failures were counted before.
 * transient: server errors (5xx and every code that is not a client error, such as -503,
 * https://core.telegram.org/api/errors#other-error-codes), transport errors and flood waits up
 * to the threshold. the wait grows by half a second per failure up to 10 s, as tgnet's
 * `ConnectionsManager` waits a second more per server failure up to 10. `FLOOD_PREMIUM_WAIT_X`
 * is always waited out (up to 5 minutes) and not counted: the part must be repeated after X
 * seconds (https://core.telegram.org/api/files); the first one of a transfer emits
 * [ClientEvent.PremiumSpeedLimited] through [premium]
 */
internal suspend fun TelegramClient.backOff(e: MtProtoException, failures: Int, retries: Int, premium: PremiumWaitNotice): Int {
    if (e is FloodWaitException && e.type == "FLOOD_PREMIUM_WAIT") {
        premium.limited(this, e.seconds)
        if (e.seconds > MAX_PREMIUM_WAIT_SECONDS) throw e
        delay(e.waitMillis)
        return failures
    }
    val attempt = failures + 1
    if (attempt > retries) throw e
    when (e) {
        is FloodWaitException -> if (e.seconds > config.floodWaitThresholdSeconds) throw e else delay(e.waitMillis)
        is RpcException -> if (e.code in CLIENT_ERROR_CODES) throw e else delay(retryDelay(attempt))
        is TransportErrorException -> delay(retryDelay(attempt))
        else -> throw e
    }
    return attempt
}

/** emits [ClientEvent.PremiumSpeedLimited] once per download or upload */
internal class PremiumWaitNotice(private val upload: Boolean) {
    private val sent = AtomicBoolean(false)

    fun limited(client: TelegramClient, seconds: Int) {
        if (sent.compareAndSet(false, true)) client.emit(ClientEvent.PremiumSpeedLimited(upload, seconds))
    }
}

/** the wait of a flood error; `FLOOD_WAIT_0` waits a second instead of retrying at once */
internal val FloodWaitException.waitMillis: Long get() = maxOf(seconds, 1) * 1000L

/** the error codes of https://core.telegram.org/api/errors that blame the request, not the server */
private val CLIENT_ERROR_CODES = setOf(303, 400, 401, 403, 404, 406, 420)

/**
 * a file call reached a media address that belongs to another cluster now (it moved): the part
 * is repeated after a new `help.getConfig` and a new file session, see [TelegramClient.clusterInvalid]
 */
internal const val CLUSTER_INVALID = "MTPROTO_CLUSTER_INVALID"

/** new configs a file part may ask for after [CLUSTER_INVALID] */
internal const val MAX_CLUSTER_REFRESHES = 2

/** the wait before the [attempt]th try again of a part */
private fun retryDelay(attempt: Int): Long = minOf(RETRY_DELAY * attempt, MAX_RETRY_DELAY)

private const val RETRY_DELAY = 500L
private const val MAX_RETRY_DELAY = 10_000L
private const val MAX_PREMIUM_WAIT_SECONDS = 300
