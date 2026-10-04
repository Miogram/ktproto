package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.transport.MtProtoTransport
import kotlinx.coroutines.CancellationException

/**
 * the usable addresses of [options]: [cdn] ones or the others, every address once. `tcpo_only`
 * ones are dropped: they need the `secret` of the option, which the client does not support
 * (https://core.telegram.org/constructor/dcOption)
 */
internal fun dcAddresses(options: List<DcOption>, test: Boolean, cdn: Boolean = false): List<DcAddress> =
    options
        .filter { it.cdn == cdn && !it.tcpoOnly }
        .map { DcAddress(it.id, it.ipAddress, it.port, test = test, media = it.mediaOnly, ipv6 = it.ipv6) }
        .distinct()

/**
 * the addresses of [dcId] in [known] in the order to try them: ipv4 before ipv6, and for [media]
 * sessions the `media_only` address before the regular one of the same ip version
 */
internal fun candidates(known: List<DcAddress>, dcId: Int, media: Boolean): List<DcAddress> =
    known.filter { it.id == dcId && (media || !it.media) }.sortedWith(compareBy({ it.ipv6 }, { !it.media }))

/**
 * connects to the first reachable of [addresses], read again for every dial so a new config
 * reaches open sessions, starting with the one that worked last
 */
internal class Dialer(
    private val addresses: () -> List<DcAddress>,
    private val open: suspend (DcAddress) -> MtProtoTransport,
    private val log: (String) -> Unit,
) {
    @Volatile private var last: DcAddress? = null

    /** the address of the last successful connection, before that the first candidate */
    val address: DcAddress get() = last ?: addresses().firstOrNull() ?: throw MtProtoException("no address")

    suspend fun dial(): MtProtoTransport {
        val known = addresses()
        val start = known.indexOf(last).coerceAtLeast(0)
        var failure: Exception? = null
        for (i in known.indices) {
            val address = known[(start + i) % known.size]
            try {
                return open(address).also { last = address }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("dc ${address.id} ${address.host}:${address.port} unreachable: ${e.message}")
                failure = e
            }
        }
        throw failure ?: MtProtoException("no address")
    }
}
