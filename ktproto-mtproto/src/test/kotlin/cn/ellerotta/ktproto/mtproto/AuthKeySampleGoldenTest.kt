package cn.ellerotta.ktproto.mtproto

import cn.ellerotta.ktproto.mtproto.functions.ReqDHParams
import cn.ellerotta.ktproto.mtproto.functions.ReqPqMulti
import cn.ellerotta.ktproto.mtproto.functions.SetClientDHParams
import cn.ellerotta.ktproto.mtproto.types.ClientDHInnerData
import cn.ellerotta.ktproto.mtproto.types.DhGenOk
import cn.ellerotta.ktproto.mtproto.types.PQInnerDataDc
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.mtproto.types.ServerDHInnerData
import cn.ellerotta.ktproto.mtproto.types.ServerDHParamsOk
import cn.ellerotta.ktproto.mtproto.types.TypeSetClientDHParamsAnswer
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Golden tests built from the byte dumps on https://core.telegram.org/mtproto/samples-auth_key.
 * Each message body (the part after auth_key_id, message_id and message_length) is compared
 * byte for byte with the serialization of the generated classes.
 */
class AuthKeySampleGoldenTest {
    private fun hex(s: String) = s.replace(" ", "").hexToByteArray()

    private val nonce = hex("51A1143FC7A3666BE4BE54D6890A02DC")
    private val serverNonce = hex("63248F6748214EAB8A2F4CC876E11974")
    private val newNonce = hex("BF8CB5BD9C5B4FE7CF24D64D281F89311576D53C0DA65A83267E57315414C9A6")

    @Test
    fun reqPqMulti() {
        // Step 1, bytes 20..40 of the sent payload.
        assertContentEquals(hex("F18E7EBE 51A1143FC7A3666BE4BE54D6890A02DC"), ReqPqMulti(nonce).toByteArray())
    }

    @Test
    fun resPq() {
        val body = hex(
            "63241605 51A1143FC7A3666BE4BE54D6890A02DC 63248F6748214EAB8A2F4CC876E11974" +
                "082E9CDB98C80CDA4B000000 15C4B51C 03000000 85FD64DE851D9DD0" +
                "A5B7F709355FC30B 216BE86C022BB4C3",
        )
        val resPq = ResPQ.decode(body)
        assertContentEquals(nonce, resPq.nonce)
        assertContentEquals(serverNonce, resPq.serverNonce)
        assertContentEquals(hex("2E9CDB98C80CDA4B"), resPq.pq)
        assertEquals(3, resPq.serverPublicKeyFingerprints.size)
        assertEquals(0xD09D1D85DE64FD85uL.toLong(), resPq.serverPublicKeyFingerprints[0])
        assertContentEquals(body, resPq.toByteArray())
        // the documented pq value 3358800871349344843
        assertEquals(3358800871349344843L, java.math.BigInteger(1, resPq.pq).toLong())
    }

    @Test
    fun pqInnerDataDc() {
        val expected = hex(
            "955FF5A9082E9CDB98C80CDA4B000000046A794259000000047012C54300000051A1143FC7A3666B" +
                "E4BE54D6890A02DC63248F6748214EAB8A2F4CC876E11974BF8CB5BD9C5B4FE7CF24D64D281F8931" +
                "1576D53C0DA65A83267E57315414C9A602000000",
        )
        val data = PQInnerDataDc(
            pq = hex("2E9CDB98C80CDA4B"),
            p = hex("6A794259"),
            q = hex("7012C543"),
            nonce = nonce,
            serverNonce = serverNonce,
            newNonce = newNonce,
            dc = 2,
        )
        assertContentEquals(expected, data.toByteArray())
        assertEquals(data, PQInnerDataDc.decode(expected))
    }

    @Test
    fun reqDhParams() {
        val encryptedData = hex(
            "07FB235B4C7728558405705E3F18B09E5E2434977C42112E50DDE7C339D5893F966E40D8C951E37D" +
                "9E32538189A83D59E005502B7CC125FBCD346EE75E33D0A26EDFFF456914245AC707B427E1DA7C7E" +
                "AADBE1DD868B81B675D516E8DD20193FD51CACDE5A2281DCC57A724C77872511F7D156AAA032C7E7" +
                "31F971F3F4C9BE9233A3A1EE782C3311B0D380C0639386B57366AB38CA232B08805095D182C1382F" +
                "1E0274D3EAE59F08AB7C8F50BB9CE75AB7A2B727A052F720B115BE65F455128B02BF182D24325589" +
                "4E1D376C4B287D45218012FBA1B9CD7619B1CF827FEAB4E00EB9722A126CC022A1DDCC094F3B7F25" +
                "8FDEE75FA21C8DA61F4136C23BADDB0C",
        )
        val request = ReqDHParams(
            nonce = nonce,
            serverNonce = serverNonce,
            p = hex("6A794259"),
            q = hex("7012C543"),
            publicKeyFingerprint = 0xD09D1D85DE64FD85uL.toLong(),
            encryptedData = encryptedData,
        )
        val bytes = request.toByteArray()
        assertEquals(320, bytes.size) // message_length in the sample
        assertContentEquals(hex("BEE412D7"), bytes.copyOfRange(0, 4))
        assertContentEquals(hex("85FD64DE851D9DD0 FE000100"), bytes.copyOfRange(52, 64))
        assertContentEquals(encryptedData, bytes.copyOfRange(64, 64 + 256))
    }

    @Test
    fun serverDhParamsOkAndInnerData() {
        val ok = ServerDHParamsOk.decode(
            hex("5C07E8D0 51A1143FC7A3666BE4BE54D6890A02DC 63248F6748214EAB8A2F4CC876E11974 FE500200") +
                ByteArray(592),
        )
        assertIs<ServerDHParamsOk>(ok)
        assertEquals(592, ok.encryptedAnswer.size)

        val answer = hex(
            "BA0D89B551A1143FC7A3666BE4BE54D6890A02DC63248F6748214EAB8A2F4CC876E1197403000000" +
                "FE000100C71CAEB9C6B1C9048E6C522F70F13F73980D40238E3E21C14934D037563D930F48198A0A" +
                "A7C14058229493D22530F4DBFA336F6E0AC925139543AED44CCE7C3720FD51F69458705AC68CD4FE" +
                "6B6B13ABDC9746512969328454F18FAF8C595F642477FE96BB2A941D5BCD1D4AC8CC49880708FA9B" +
                "378E3C4F3A9060BEE67CF9A4A4A695811051907E162753B56B0F6B410DBA74D8A84B2A14B3144E0E" +
                "F1284754FD17ED950D5965B4B9DD46582DB1178D169C6BC465B0D6FF9CA3928FEF5B9AE4E418FC15" +
                "E83EBEA0F87FA9FF5EED70050DED2849F47BF959D956850CE929851F0D8115F635B105EE2E4E15D0" +
                "4B2454BF6F4FADF034B10403119CD8E3B92FCC5BFE0001008539DB1E497692EE8BD112463F5F2669" +
                "9039792151BE8B575AA56D8914EDBAA242C2A8096FFAB06211B36291FC4994CB0FDFD37389DF8886" +
                "F2C6B634C0D01B1C8EBD3E9BE1F49B4A8BD33C3952EF1CEC5E9425CD9C2136CA482A521F9ACC86BE" +
                "A7D8E224F3D6D78A7F734961EED863EA52EC399C58AE94B733E4CB0AFC728926FB2F457D4AB89576" +
                "D8067489E323DF8702DEC6EFA2EAF1D85548748D2DFA62925920563076F143D8AE852BCAE6155337" +
                "1BEDA580FEBD952AC7C7C1AFBB3F15934CE815716C6C362F9382BE91DC6F964E97C1A308D63FC1E4" +
                "DFB2B8395A3E7B9A996C2DD3086488EB281301BEEC1ECEDD00296D76AC7EF7B786EA82F0FA7896DB" +
                "6170466A",
        )
        val inner = ServerDHInnerData.decode(answer)
        assertContentEquals(nonce, inner.nonce)
        assertContentEquals(serverNonce, inner.serverNonce)
        assertEquals(3, inner.g)
        assertEquals(256, inner.dhPrime.size)
        assertEquals(256, inner.gA.size)
        assertEquals(1783001185, inner.serverTime)
        assertContentEquals(answer, inner.toByteArray())
    }

    @Test
    fun clientDhInnerDataAndSetParams() {
        val gB = hex(
            "2EE7B6CC1343B2D39A1AAB034551C9912E5DEE8047C6C62FFBD42B5E1894CFCB79EFEF794135A9FA" +
                "A3F32C88D5D6D19F75289A5362984AC02A53A4E49E78C07E78C35FF505BC707F7F64E9AAA4BFBD0D" +
                "BB11E3CACE330048C629DB154463731A2833E11130328EDE8C1230B246D1D999A0336CAC5B32BE57" +
                "80253DE10BAA6513A5A079F2B9D6A59DB7799E97915F556C89407617BE822C7F65532C8E37792442" +
                "EDD83793940F5606BC1994B4964ED3458C9AD513977F217699D32368315C7BB07D99C9EE77DE069E" +
                "62E4A4DFDB16F4F911AA1AEF7373A2F49185501BE684A777772BFC4BD99E38FA51014A3E059543BD" +
                "CF213977FE913E8A3D881C2EB5523B04",
        )
        val data = ClientDHInnerData(nonce = nonce, serverNonce = serverNonce, retryId = 0L, gB = gB)
        val bytes = data.toByteArray()
        assertContentEquals(hex("54B64366"), bytes.copyOfRange(0, 4))
        assertContentEquals(nonce, bytes.copyOfRange(4, 20))
        assertContentEquals(serverNonce, bytes.copyOfRange(20, 36))
        assertContentEquals(ByteArray(8), bytes.copyOfRange(36, 44))
        assertContentEquals(hex("FE000100") + gB, bytes.copyOfRange(44, bytes.size))

        val set = SetClientDHParams(nonce = nonce, serverNonce = serverNonce, encryptedData = ByteArray(336))
        assertEquals(376, set.toByteArray().size) // message_length in the sample
    }

    @Test
    fun dhGenOk() {
        val body = hex(
            "34F7CB3B 51A1143FC7A3666BE4BE54D6890A02DC 63248F6748214EAB8A2F4CC876E11974" +
                "AA404B58DF404D8F363772B14CE5A56F",
        )
        val answer = TypeSetClientDHParamsAnswer.decode(body)
        assertIs<DhGenOk>(answer)
        assertContentEquals(hex("AA404B58DF404D8F363772B14CE5A56F"), answer.newNonceHash1)
    }
}
