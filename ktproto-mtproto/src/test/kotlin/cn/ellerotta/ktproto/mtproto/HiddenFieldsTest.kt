package cn.ellerotta.ktproto.mtproto

import cn.ellerotta.ktproto.mtproto.types.BindAuthKeyInner
import cn.ellerotta.ktproto.mtproto.types.ClientDHInnerData
import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.mtproto.types.ServerDHInnerData
import kotlin.test.Test
import kotlin.test.assertEquals

/** key material never reaches `toString`, and so no log: nonces, dh values, salts, key and session ids of a binding */
class HiddenFieldsTest {
    private val bytes = ByteArray(16) { it.toByte() }

    @Test
    fun handshakeValuesAreHidden() {
        assertEquals(
            "ResPQ(nonce=<hidden>, serverNonce=<hidden>, pq=[8 bytes 17ed48941a08f981], serverPublicKeyFingerprints=[1])",
            ResPQ(bytes, bytes, byteArrayOf(0x17, 0xed.toByte(), 0x48, 0x94.toByte(), 0x1a, 0x08, 0xf9.toByte(), 0x81.toByte()), listOf(1L)).toString(),
        )
        assertEquals(
            "ServerDHInnerData(nonce=<hidden>, serverNonce=<hidden>, g=3, dhPrime=<hidden>, gA=<hidden>, serverTime=5)",
            ServerDHInnerData(bytes, bytes, 3, bytes, bytes, 5).toString(),
        )
        assertEquals("ClientDHInnerData(nonce=<hidden>, serverNonce=<hidden>, retryId=0, gB=<hidden>)", ClientDHInnerData(bytes, bytes, 0, bytes).toString())
    }

    @Test
    fun saltsAndBindingsAreHidden() {
        assertEquals("FutureSalt(validSince=1, validUntil=2, salt=<hidden>)", FutureSalt(1, 2, 42).toString())
        assertEquals(
            "BindAuthKeyInner(nonce=<hidden>, tempAuthKeyId=<hidden>, permAuthKeyId=<hidden>, tempSessionId=<hidden>, expiresAt=9)",
            BindAuthKeyInner(1, 2, 3, 4, 9).toString(),
        )
    }
}
