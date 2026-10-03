package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.transport.MtProtoTransport
import kotlinx.coroutines.CancellationException

/**
 * the usable addresses of [options]: [cdn] ones or the others, `tcpo_only` ones only with
 * [obfuscated] transports, the first one per dc, kind and ip version
 */
internal fun dcAddresses(options: List<DcOption>, obfuscated: Boolean, test: Boolean, cdn: Boolean = false): List<DcAddress> =
    options
        .filter { it.cdn == cdn && (!it.tcpoOnly || obfuscated) }
        .distinctBy { Triple(it.id, it.mediaOnly, it.ipv6) }
        .map { DcAddress(it.id, it.ipAddress, it.port, test = test, media = it.mediaOnly, ipv6 = it.ipv6) }

/**
 * the addresses of [dcId] in [known] in the order to try them: ipv4 before ipv6, and for [media]
 * sessions the `media_only` address before the regular one of the same ip version
 */
internal fun candidates(known: List<DcAddress>, dcId: Int, media: Boolean): List<DcAddress> =
    known.filter { it.id == dcId && (media || !it.media) }.sortedWith(compareBy({ it.ipv6 }, { !it.media }))

/** connects to the first reachable of [addresses], starting with the one that worked last */
internal class Dialer(
    private val addresses: List<DcAddress>,
    private val open: suspend (DcAddress) -> MtProtoTransport,
    private val log: (String) -> Unit,
) {
    init {
        require(addresses.isNotEmpty()) { "no addresses" }
    }

    @Volatile private var preferred = 0

    /** the address of the last successful connection, before that the first candidate */
    val address: DcAddress get() = addresses[preferred]

    suspend fun dial(): MtProtoTransport {
        var failure: Exception? = null
        for (i in addresses.indices) {
            val index = (preferred + i) % addresses.size
            val address = addresses[index]
            try {
                return open(address).also { preferred = index }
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
