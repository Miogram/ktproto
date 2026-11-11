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

    @Test
    fun theSameNetworkRetriesOnlyWhenItComesBack() {
        val vpnOverWifi = 0b10010L
        val vpnAlone = 0b10000L
        val changes = NetworkChanges(current = wifi)
        // the first callback only tells the state, repeating it is no transition (signal strength, bandwidth)
        assertFalse(changes.onState(wifi, validated = true, transports = vpnOverWifi))
        repeat(3) { assertFalse(changes.onState(wifi, validated = true, transports = vpnOverWifi)) }
        // wifi goes away under the vpn: nothing to retry on yet
        assertFalse(changes.onState(wifi, validated = false, transports = vpnAlone))
        // validated again: once
        assertTrue(changes.onState(wifi, validated = true, transports = vpnOverWifi))
        assertFalse(changes.onState(wifi, validated = true, transports = vpnOverWifi))
        // the vpn stays validated while its underlying network changes
        assertTrue(changes.onState(wifi, validated = true, transports = vpnAlone))
        assertFalse(changes.onState(wifi, validated = true, transports = vpnAlone))
    }

    @Test
    fun aVpnComingUpOrGoingDownOverTheSameWifiIsANewNetwork() {
        val vpn = 102L
        val vpnAgain = 103L
        val vpnOverWifi = 0b10010L
        val changes = NetworkChanges(current = wifi)
        // the vpn comes up over wifi: a new default network, every connection moves onto it
        assertTrue(changes.onCapabilities(vpn, internet = true))
        // its capability updates (bandwidth, signal) are nothing new
        repeat(3) {
            assertFalse(changes.onCapabilities(vpn, internet = true))
            assertFalse(changes.onState(vpn, validated = true, transports = vpnOverWifi))
        }
        // the vpn drops: wifi is the default network again
        changes.onLost(vpn)
        assertTrue(changes.onCapabilities(wifi, internet = true))
        // and back, under a new network id as every vpn session gets
        assertTrue(changes.onCapabilities(vpnAgain, internet = true))
    }
}
