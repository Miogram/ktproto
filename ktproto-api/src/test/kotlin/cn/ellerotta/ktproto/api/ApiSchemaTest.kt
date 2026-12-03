package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.account.UpdateStatus
import cn.ellerotta.ktproto.api.functions.contacts.GetContactIDs
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputPeerEmpty
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.NearestDc
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ApiSchemaTest {
    @Test
    fun layerComesFromTheSchemaHeader() {
        assertEquals(236, LAYER)
    }

    @Test
    fun genericWrappersNestTheQuery() {
        val request = InvokeWithLayer(
            layer = LAYER,
            query = InitConnection(
                apiId = 12345,
                deviceModel = "d",
                systemVersion = "s",
                appVersion = "a",
                systemLangCode = "en",
                langPack = "",
                langCode = "en",
                query = GetNearestDc,
            ),
        )
        val r = TlReader(request.toByteArray())
        assertEquals(0xda9b0d0d.toInt(), r.readInt()) // invokeWithLayer
        assertEquals(236, r.readInt())
        assertEquals(0xc1cd5ea9.toInt(), r.readInt()) // initConnection
        assertEquals(0, r.readInt()) // flags: no proxy, no params
        assertEquals(12345, r.readInt())
        assertEquals(listOf("d", "s", "a", "en", "", "en"), List(6) { r.readString() })
        assertEquals(0x1fb33026, r.readInt()) // help.getNearestDc
        assertEquals(0, r.remaining)

        // the wrapper decodes the result with the decoder of the innermost query
        val result = NearestDc(country = "NL", thisDc = 2, nearestDc = 4)
        val decoded = request.decodeResult(TlReader(result.toByteArray()))
        assertEquals(result, decoded)
    }

    @Test
    fun flagsAreComputedFromOptionalFields() {
        val option = DcOption(ipv6 = true, static = true, id = 2, ipAddress = "::1", port = 443, secret = byteArrayOf(1))
        val r = TlReader(option.toByteArray())
        assertEquals(DcOption.CONSTRUCTOR_ID, r.readInt())
        assertEquals((1 shl 0) or (1 shl 4) or (1 shl 10), r.readInt())
        val back = DcOption.decode(option.toByteArray())
        assertTrue(back.ipv6)
        assertFalse(back.mediaOnly)
        assertTrue(back.static)
        assertContentEquals(byteArrayOf(1), back.secret)
        assertEquals(option, back)

        val plain = DcOption(id = 1, ipAddress = "1.2.3.4", port = 80)
        val r2 = TlReader(plain.toByteArray())
        r2.readInt()
        assertEquals(0, r2.readInt())
    }

    @Test
    fun sharedFlagBitRequiresAllFields() {
        // config: suggested_lang_code, lang_pack_version and base_lang_pack_version share flags.2
        val sample = cn.ellerotta.ktproto.api.samples.allSamples()
            .first { it.name == "config (full)" }.value as cn.ellerotta.ktproto.api.types.Config
        val broken = cn.ellerotta.ktproto.api.types.Config(
            date = sample.date, expires = sample.expires, testMode = sample.testMode, thisDc = sample.thisDc,
            dcOptions = sample.dcOptions, dcTxtDomainName = sample.dcTxtDomainName,
            chatSizeMax = 1, megagroupSizeMax = 1, forwardedCountMax = 1, onlineUpdatePeriodMs = 1,
            offlineBlurTimeoutMs = 1, offlineIdleTimeoutMs = 1, onlineCloudTimeoutMs = 1,
            notifyCloudDelayMs = 1, notifyDefaultDelayMs = 1, pushChatPeriodMs = 1, pushChatLimit = 1,
            editTimeLimit = 1, revokeTimeLimit = 1, revokePmTimeLimit = 1, ratingEDecay = 1,
            stickersRecentLimit = 1, channelsReadMediaPeriod = 1, callReceiveTimeoutMs = 1,
            callRingTimeoutMs = 1, callConnectTimeoutMs = 1, callPacketTimeoutMs = 1, meUrlPrefix = "",
            captionLengthMax = 1, messageLengthMax = 1, webfileDcId = 1,
            suggestedLangCode = "en", // lang_pack_version and base_lang_pack_version missing
        )
        assertFailsWith<IllegalArgumentException> { broken.toByteArray() }
    }

    @Test
    fun boolAndVectorResults() {
        val w = TlWriter()
        w.writeBool(true)
        assertTrue(UpdateStatus(offline = false).decodeResult(TlReader(w.toByteArray())))
        val v = TlWriter()
        v.writeVector(listOf(1, 2, 3)) { writeInt(it) }
        assertEquals(listOf(1, 2, 3), GetContactIDs(hash = 0).decodeResult(TlReader(v.toByteArray())))
    }

    @Test
    fun typeDecoderDispatchesOnConstructor() {
        val user = InputPeerUser(userId = 1, accessHash = 2)
        assertEquals(user, TypeInputPeer.decode(user.toByteArray()))
        assertSame(InputPeerEmpty, TypeInputPeer.decode(InputPeerEmpty.toByteArray()))
        val unknown = byteArrayOf(1, 2, 3, 4)
        val e = assertFailsWith<TlDecodeException> { TypeInputPeer.decode(unknown) }
        assertEquals(0x04030201, e.constructorId)
    }

    @Test
    fun objectsAndToString() {
        assertIs<cn.ellerotta.ktproto.tl.TlFunction<NearestDc>>(GetNearestDc)
        assertEquals("GetNearestDc", GetNearestDc.toString())
        assertEquals("InputPeerUser(userId=1, accessHash=<hidden>)", InputPeerUser(1, 2).toString())
        assertEquals(
            "DcOption(ipv6=false, mediaOnly=false, tcpoOnly=false, cdn=false, static=false, thisPortOnly=false, " +
                "id=1, ipAddress=a, port=2, secret=<hidden>)",
            DcOption(id = 1, ipAddress = "a", port = 2, secret = byteArrayOf(10, -1)).toString(),
        )
    }
}
