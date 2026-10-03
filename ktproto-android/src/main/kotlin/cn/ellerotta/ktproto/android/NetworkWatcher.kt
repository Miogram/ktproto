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
 * on a dead socket; the network in use when watching starts does not count. needs
 * `ACCESS_NETWORK_STATE`, which the library manifest declares. close the result to stop watching
 */
public fun TelegramClient.watchNetwork(context: Context): AutoCloseable {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val changes = NetworkChanges(manager.activeNetwork?.networkHandle)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (changes.onCapabilities(network.networkHandle, internet)) reconnectNow()
        }

        override fun onLost(network: Network) {
            changes.onLost(network.networkHandle)
        }
    }
    manager.registerDefaultNetworkCallback(callback)
    val open = AtomicBoolean(true)
    return AutoCloseable { if (open.getAndSet(false)) manager.unregisterNetworkCallback(callback) }
}

/**
 * decides when a default network callback means a new network: [current] is the handle of the
 * network the client uses, null when offline
 */
internal class NetworkChanges(private var current: Long?) {
    /** the default network [handle] has these capabilities; true if the client should reconnect */
    @Synchronized
    fun onCapabilities(handle: Long, internet: Boolean): Boolean {
        if (!internet || handle == current) return false
        current = handle
        return true
    }

    /** the default network [handle] is gone; the next network with internet is a change */
    @Synchronized
    fun onLost(handle: Long) {
        if (handle == current) current = null
    }
}
