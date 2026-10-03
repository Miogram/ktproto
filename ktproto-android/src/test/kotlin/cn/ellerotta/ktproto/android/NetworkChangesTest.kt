package cn.ellerotta.ktproto.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkChangesTest {
    private val wifi = 100L
    private val mobile = 101L

    @Test
    fun theNetworkInUseIsNotAChange() {
        val changes = NetworkChanges(current = wifi)
        // registering reports the current default network, later callbacks update its capabilities
        assertFalse(changes.onCapabilities(wifi, internet = true))
        assertFalse(changes.onCapabilities(wifi, internet = true))
    }

    @Test
    fun switchingNetworksReconnectsOnce() {
        val changes = NetworkChanges(current = wifi)
        assertTrue(changes.onCapabilities(mobile, internet = true))
        assertFalse(changes.onCapabilities(mobile, internet = true))
        // the old network going away after the switch is not a change
        changes.onLost(wifi)
        assertFalse(changes.onCapabilities(mobile, internet = true))
    }

    @Test
    fun aNetworkWithoutInternetWaits() {
        val changes = NetworkChanges(current = wifi)
        assertFalse(changes.onCapabilities(mobile, internet = false))
        assertTrue(changes.onCapabilities(mobile, internet = true))
    }

    @Test
    fun backFromOfflineReconnects() {
        val airplane = NetworkChanges(current = wifi)
        airplane.onLost(wifi)
        assertTrue(airplane.onCapabilities(wifi, internet = true))
        // watching started without a network
        val offline = NetworkChanges(current = null)
        assertTrue(offline.onCapabilities(mobile, internet = true))
    }
}
