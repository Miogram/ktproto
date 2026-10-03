package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.TransportErrorException
import kotlinx.coroutines.delay

/**
 * waits before the [attempt]th retry of a file part that failed with [e], or rethrows [e] when
 * it is not transient (5xx, transport errors, flood waits under the threshold) or the
 * [retries] are used up
 */
internal suspend fun TelegramClient.backOff(e: MtProtoException, attempt: Int, retries: Int) {
    if (attempt > retries) throw e
    when (e) {
        is FloodWaitException -> if (e.seconds > config.floodWaitThresholdSeconds) throw e else delay(e.seconds * 1000L)
        is RpcException -> if (e.code < 500) throw e else delay(RETRY_DELAY * attempt)
        is TransportErrorException -> delay(RETRY_DELAY * attempt)
        else -> throw e
    }
}

private const val RETRY_DELAY = 500L
