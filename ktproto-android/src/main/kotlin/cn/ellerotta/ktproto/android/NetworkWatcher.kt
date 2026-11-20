package cn.ellerotta.ktproto.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import cn.ellerotta.ktproto.client.TelegramClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * reconnects at once when the default network changes to another network with internet (wifi to
 * mobile, back from airplane mode), instead of waiting out the reconnect backoff or a ping timeout
 * on a dead socket; the network in use when watching starts does not count. when the same default
 * network becomes validated again or runs over other transports (wifi back under a vpn, whose
 * network stays the same), a reconnect wait ends without touching open connections
 * ([TelegramClient.retryNow]). either is a line in the config's protocol logger. needs
 * `ACCESS_NETWORK_STATE`, which the library manifest declares. close the result to stop watching
 */
public fun TelegramClient.watchNetwork(context: Context): AutoCloseable {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val changes = NetworkChanges(manager.activeNetwork?.networkHandle)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val validated = internet && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val transports = TRANSPORTS.fold(0L) { bits, transport -> if (capabilities.hasTransport(transport)) bits or (1L shl transport) else bits }
            val handle = network.networkHandle
            val moved = changes.onCapabilities(handle, internet)
            val back = changes.onState(handle, validated, transports)
            if (moved) {
                config.logger?.log("a new default network: reconnecting now")
                reconnectNow()
            } else if (back) {
                config.logger?.log("the default network works again: connecting what waits")
                retryNow()
            }
        }

        override fun onLost(network: Network) {
            changes.onLost(network.networkHandle)
        }
    }
    manager.registerDefaultNetworkCallback(callback)
    val open = AtomicBoolean(true)
    return AutoCloseable { if (open.getAndSet(false)) manager.unregisterNetworkCallback(callback) }
}

// a vpn's capabilities carry the transports of the networks under it
private val TRANSPORTS = intArrayOf(
    NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_BLUETOOTH,
    NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI_AWARE,
    NetworkCapabilities.TRANSPORT_LOWPAN, NetworkCapabilities.TRANSPORT_USB,
)

/**
 * decides when a default network callback means a new network: [current] is the handle of the
 * network the client uses, null when offline
 */
internal class NetworkChanges(private var current: Long?) {
    // what the last callback said of the default network
    private var lastHandle: Long? = null
    private var lastValidated = false
    private var lastTransports = 0L

    /** the default network [handle] has these capabilities; true if the client should reconnect */
    @Synchronized
    fun onCapabilities(handle: Long, internet: Boolean): Boolean {
        if (!internet || handle == current) return false
        current = handle
        return true
    }

    /**
     * the default network [handle] is [validated] or not and runs over [transports] (a bit per
     * transport); true if waiting connections should try again: the same network turned validated,
     * or a validated one runs over other transports. a callback that repeats the last state is none
     */
    @Synchronized
    fun onState(handle: Long, validated: Boolean, transports: Long): Boolean {
        val back = handle == lastHandle && validated && (!lastValidated || transports != lastTransports)
        lastHandle = handle
        lastValidated = validated
        lastTransports = transports
        return back
    }

    /** the default network [handle] is gone; the next network with internet is a change */
    @Synchronized
    fun onLost(handle: Long) {
        if (handle == current) current = null
    }
}
