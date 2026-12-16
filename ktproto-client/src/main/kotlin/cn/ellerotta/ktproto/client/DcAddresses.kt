package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.ipLiteral
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/**
 * the usable addresses of [options]: [cdn] ones or the others, every address once. `tcpo_only`
 * ones are dropped: they need the `secret` of the option, which the client does not support
 * (https://core.telegram.org/constructor/dcOption). so is an address that is no ip literal: a name
 * with a `:` would be looked up outside a socks5 proxy, and telegram sends none
 */
internal fun dcAddresses(options: List<DcOption>, test: Boolean, cdn: Boolean = false): List<DcAddress> =
    options
        .filter { it.cdn == cdn && !it.tcpoOnly && ipLiteral(it.ipAddress) != null }
        .map { DcAddress(it.id, it.ipAddress, it.port, test = test, media = it.mediaOnly, ipv6 = it.ipv6) }
        .distinct()

/**
 * the addresses of [dcId] in [known] in the order to try them: ipv4 before ipv6, and for [media]
 * sessions the `media_only` address before the regular one of the same ip version
 */
internal fun candidates(known: List<DcAddress>, dcId: Int, media: Boolean): List<DcAddress> =
    known.filter { it.id == dcId && (media || !it.media) }.sortedWith(compareBy({ it.ipv6 }, { !it.media }))

/**
 * the addresses of [all] a file session dials: those of the ip version [ipv6] of the main session when there are any (a
 * vpn may route ipv4 and ipv6 out different ways, and telegram would see the login in two places), of those the
 * `media_only` ones when there are any, since telegram wants download connections on a dc's download addresses
 * whenever it has some: parallel sessions belong on media dcs, the main dc takes one main session per login
 * (https://core.telegram.org/api/errors#406-not-acceptable). with [regular] the regular ones of that ip version instead,
 * for a file session whose media addresses do not work ([MediaRoute])
 */
internal fun fileAddresses(all: List<DcAddress>, ipv6: Boolean?, regular: Boolean = false): List<DcAddress> {
    val version = if (ipv6 == null) all else all.filter { it.ipv6 == ipv6 }.ifEmpty { all }
    return version.filter { it.media != regular }.ifEmpty { version }
}

/**
 * more than this written on a connection that read nothing: the write may still be on its way, in a vpn on the phone that took
 * a whole upload part at once and an uplink that does not move, so the connection says nothing about its address. pings, key
 * exchanges and download calls stay under it; one upload part of 128 kb does not
 */
internal const val QUEUED_WRITE_BYTES = 16 * 1024

/** [transport] ended with nothing read and no large write still on its way: its address answered nothing it got */
internal fun silent(transport: MtProtoTransport): Boolean = transport.bytesRead == 0L && transport.bytesWritten <= QUEUED_WRITE_BYTES

/**
 * the addresses one file session of [dcId] takes: the dc's media ones, or its regular ones ([regular]) after
 * [FALLBACK_AFTER] dials in a row onto a media address failed or gave a connection that ended before a byte came back (a
 * network or vpn that breaks the media ips leaves every download stalled while the main session works, and the regular
 * addresses of the same dc serve files as well). a connection that read nothing after a large write ([QUEUED_WRITE_BYTES])
 * counts half: an uplink that stalls under an upload part ends such connections on every address alike, a black hole behind
 * the media address too. a media connection that read a byte starts the count over. the switch holds for the session: the
 * next one, after the idle file sessions closed, starts on the media addresses again. on the regular address the session
 * goes on with the dc's bound regular key, the main session's (`TemporaryKeys.boundKey`), and makes one only without it
 */
internal class MediaRoute(private val dcId: Int, private val log: (String) -> Unit) {
    /** the session dials the regular addresses of its dc */
    @Volatile var regular: Boolean = false
        private set

    // in halves: a failure counts 2, a connection that read nothing after a large write 1
    private var failures = 0

    // the last connection onto a media address, judged by the dial after it
    private var lastMedia: MtProtoTransport? = null

    /** a dial of [dialer], counted while it goes to a media address; the caller hands a connection it keeps to [opened] */
    suspend fun dial(dialer: Dialer): MtProtoTransport {
        judgeLast()
        return try {
            dialer.dial()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (dialer.address.media) failed("no connect", 2)
            throw e
        }
    }

    /** the session goes on with [transport] to [address] */
    @Synchronized
    fun opened(transport: MtProtoTransport, address: DcAddress) {
        lastMedia = transport.takeIf { address.media }
    }

    @Synchronized
    private fun judgeLast() {
        val last = lastMedia ?: return
        lastMedia = null
        when {
            last.bytesRead > 0 -> failures = 0
            silent(last) -> failed("nothing read", 2)
            else -> failed("nothing read after a write of ${last.bytesWritten / 1024} kb", 1)
        }
    }

    @Synchronized
    private fun failed(how: String, halves: Int) {
        if (regular) return
        failures += halves
        if (failures < 2 * FALLBACK_AFTER) return
        regular = true
        log("the media address of dc $dcId failed in a row, last $how: this file session goes over the regular address")
    }

    private companion object {
        // two failed media dials are enough to tell a broken media path from a passing hiccup
        const val FALLBACK_AFTER = 2
    }
}

/**
 * connects to the first reachable of [addresses], read again for every dial so a new config
 * reaches open sessions, starting with the one that worked last. the attempts overlap like happy
 * eyeballs (https://www.rfc-editor.org/rfc/rfc8305#section-5): the next address starts when the
 * one before failed or did not connect within [attemptDelayMillis], the first connection wins and
 * the others are closed, as is every connection of a dial given up. an address whose last
 * connection never received a byte ([silent]: a vpn or proxy that accepts any tcp connect and then resets
 * it, a black hole behind it) is tried after the others, so a dial after a failed connection moves on to the next
 * address of the dc
 */
internal class Dialer(
    private val addresses: () -> List<DcAddress>,
    private val open: suspend (DcAddress) -> MtProtoTransport,
    private val log: (String) -> Unit,
    private val attemptDelayMillis: Long = ATTEMPT_DELAY_MILLIS,
) {
    @Volatile private var last: DcAddress? = null

    // the connection of the last dial, which shows whether [last] answered
    @Volatile private var lastTransport: MtProtoTransport? = null

    /** the address of the last successful connection, before that the first candidate */
    val address: DcAddress get() = last ?: addresses().firstOrNull() ?: throw MtProtoException("no address")

    private class Attempt(val address: DcAddress, val transport: MtProtoTransport?, val failure: Exception?)

    suspend fun dial(): MtProtoTransport {
        val known = addresses()
        if (known.isEmpty()) throw MtProtoException("no address")
        val previous = known.indexOf(last)
        val passOver = previous >= 0 && lastTransport?.let { silent(it) } == true
        if (passOver) log("dc ${known[previous].id} ${known[previous].host}:${known[previous].port} sent nothing on the last connection, trying the next address first")
        val start = if (previous < 0) 0 else if (passOver) (previous + 1) % known.size else previous
        var won: MtProtoTransport? = null
        try {
            return coroutineScope { race(List(known.size) { known[(start + it) % known.size] }).also { won = it } }
        } catch (e: Throwable) {
            // given up as the scope waited for the other attempts to end: nobody takes the connection that won
            won?.close()
            throw e
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun CoroutineScope.race(order: List<DcAddress>): MtProtoTransport {
        // a connection nobody takes is closed: one that lost the race, or one that opened as the dial was given up, left in
        // the channel or handed to a wait cancelled before it resumed
        val results = Channel<Attempt>(Channel.UNLIMITED) { it.transport?.close() }
        var started = 0
        var running = 0
        fun next() {
            val address = order[started++]
            running++
            launch {
                val attempt = try {
                    Attempt(address, open(address), null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Attempt(address, null, e)
                }
                // a connection that lost the race or came after the dial ended
                if (!results.trySend(attempt).isSuccess) attempt.transport?.close()
            }
        }
        try {
            next()
            while (true) {
                // the next address starts when no attempt came within the delay; an attempt that comes as it ends is taken.
                // a timeout around a receive could cancel the receive after the channel had handed it the attempt: the race
                // lost the attempt and, once every other address had failed, waited for it for good
                val attempt = select<Attempt?> {
                    results.onReceive { it }
                    if (started < order.size) onTimeout(attemptDelayMillis) { null }
                }
                if (attempt == null) {
                    next()
                    continue
                }
                running--
                val transport = attempt.transport
                if (transport != null) {
                    last = attempt.address
                    lastTransport = transport
                    return transport
                }
                log("dc ${attempt.address.id} ${attempt.address.host}:${attempt.address.port} unreachable: ${attempt.failure?.message}")
                if (started < order.size) next() else if (running == 0) throw attempt.failure ?: MtProtoException("no address")
            }
        } finally {
            results.cancel()
            coroutineContext.cancelChildren()
        }
    }

    private companion object {
        // the connection attempt delay of rfc 8305
        const val ATTEMPT_DELAY_MILLIS = 250L
    }
}
