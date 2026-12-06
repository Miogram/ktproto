package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * when the sessions of each auth key last started over for an answer of an older layer, shared by the sessions of a
 * client, so a server that keeps answering in an older layer costs one reconnect per key and interval, not a loop. see
 * https://core.telegram.org/api/invoking#layers
 */
@InternalKtprotoApi
public class LayerResets {
    private val last = HashMap<Long, Long>()

    /** whether key [authKeyId] may start over at [nowMillis], at most once in [intervalMillis]; a yes counts as its time */
    @Synchronized
    internal fun take(authKeyId: Long, nowMillis: Long, intervalMillis: Long): Boolean {
        val before = last[authKeyId]
        if (before != null && nowMillis - before < intervalMillis) return false
        last[authKeyId] = nowMillis
        return true
    }
}
