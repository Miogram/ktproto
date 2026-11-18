package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.account.RegisterDevice
import cn.ellerotta.ktproto.api.functions.auth.CheckPassword
import cn.ellerotta.ktproto.api.functions.auth.ImportBotAuthorization
import cn.ellerotta.ktproto.api.functions.auth.ImportLoginToken
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.messages.CheckUrlAuthMatchCode
import cn.ellerotta.ktproto.api.functions.messages.ImportChatInvite
import cn.ellerotta.ktproto.api.functions.messages.StartBot
import cn.ellerotta.ktproto.api.types.Authorization
import cn.ellerotta.ktproto.api.types.ChatInviteExported
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DataJSON
import cn.ellerotta.ktproto.api.types.InputCheckPasswordSRP
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputInvoiceSlug
import cn.ellerotta.ktproto.api.types.InputPaymentCredentials
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.InputPhoneContact
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.PasswordKdfAlgoUnknown
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.SecurePasswordKdfAlgoUnknown
import cn.ellerotta.ktproto.api.types.WebPageEmpty
import cn.ellerotta.ktproto.api.types.account.Password
import cn.ellerotta.ktproto.api.types.account.TmpPassword
import cn.ellerotta.ktproto.api.types.auth.ExportedAuthorization
import cn.ellerotta.ktproto.api.types.auth.LoginToken
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.auth.SentCodeTypeEmailCode
import cn.ellerotta.ktproto.api.types.auth.SentCodeTypeFirebaseSms
import cn.ellerotta.ktproto.api.types.auth.SentCodeTypeSms
import cn.ellerotta.ktproto.api.types.storage.FileJpeg
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** secrets and private texts never reach `toString`, and so no log: codes, tokens, passwords, hints, links, ips, messages; phones masked */
class HiddenFieldsTest {
    private val bytes = byteArrayOf(1, 2, 3, 4)

    @Test
    fun loginCodesAndTheApiHashAreHidden() {
        assertEquals(
            "SendCode(phoneNumber=+7999 *** ** 67, apiId=1, apiHash=<hidden>, settings=CodeSettings(allowFlashcall=false, currentNumber=false, " +
                "allowAppHash=false, allowMissedCall=false, allowFirebase=false, unknownNumber=false, logoutTokens=<hidden>, token=null, appSandbox=null))",
            SendCode("79991234567", 1, "0123456789abcdef", CodeSettings(logoutTokens = listOf(bytes))).toString(),
        )
        assertEquals(
            "SentCode(type=SentCodeTypeSms(length=5), phoneCodeHash=<hidden>, nextType=null, timeout=null)",
            SentCode(SentCodeTypeSms(5), "c0ffee").toString(),
        )
        assertEquals(
            "SignIn(phoneNumber=+1650 *** ** 00, phoneCodeHash=<hidden>, phoneCode=<hidden>, emailVerification=null)",
            SignIn("16502530000", "c0ffee", "12345").toString(),
        )
        assertEquals("ImportBotAuthorization(flags=0, apiId=1, apiHash=<hidden>, botAuthToken=<hidden>)", ImportBotAuthorization(0, 1, "h", "1:t").toString())
    }

    @Test
    fun passwordsAndTokensAreHidden() {
        val srp = InputCheckPasswordSRP(7, bytes, bytes)
        assertEquals("InputCheckPasswordSRP(srpId=7, A=<hidden>, M1=<hidden>)", srp.toString())
        assertEquals("CheckPassword(password=<hidden>)", CheckPassword(srp).toString())
        assertEquals("LoginToken(expires=9, token=<hidden>)", LoginToken(9, bytes).toString())
        assertEquals("ImportLoginToken(token=<hidden>)", ImportLoginToken(bytes).toString())
        assertEquals("ExportedAuthorization(id=3, bytes=<hidden>)", ExportedAuthorization(3, bytes).toString())
        assertEquals(
            "RegisterDevice(noMuted=false, tokenType=2, token=<hidden>, appSandbox=false, secret=<hidden>, otherUids=[])",
            RegisterDevice(tokenType = 2, token = "fcm", appSandbox = false, secret = bytes, otherUids = emptyList()).toString(),
        )
    }

    @Test
    fun fileContentsAndReferencesAreHiddenPhonesMasked() {
        assertEquals("File(type=FileJpeg, mtime=1, bytes=<hidden>)", File(FileJpeg, 1, bytes).toString())
        assertEquals(
            "InputDocumentFileLocation(id=1, accessHash=<hidden>, fileReference=<hidden>, thumbSize=)",
            InputDocumentFileLocation(1, 2, bytes, "").toString(),
        )
        assertEquals(
            "InputPhoneContact(clientId=1, phone=+7999 *** ** 67, firstName=<hidden>, lastName=<hidden>, note=null)",
            InputPhoneContact(1, "+7 999 123-45-67", "a", "b").toString(),
        )
    }

    @Test
    fun hintsLinksAddressesAndTextsAreHidden() {
        val password = Password(
            hint = "my cat", emailUnconfirmedPattern = "a***@b.c", newAlgo = PasswordKdfAlgoUnknown,
            newSecureAlgo = SecurePasswordKdfAlgoUnknown, secureRandom = bytes, loginEmailPattern = "x***@y.z",
        ).toString()
        for (field in listOf("hint", "emailUnconfirmedPattern", "loginEmailPattern")) assertContains(password, "$field=<hidden>")
        val invite = ChatInviteExported(link = "https://t.me/+AbCdEf", adminId = 1, date = 2).toString()
        assertContains(invite, "link=<hidden>")
        val session = Authorization(
            hash = 1, deviceModel = "d", platform = "p", systemVersion = "s", apiId = 1, appName = "a", appVersion = "1",
            dateCreated = 1, dateActive = 2, ip = "203.0.113.7", country = "NL", region = "x",
        ).toString()
        assertContains(session, "ip=<hidden>")
        assertEquals("WebPageEmpty(id=1, url=<hidden>)", WebPageEmpty(1, "https://example.com/private").toString())
        val message = Message(id = 1, peerId = PeerUser(1), date = 2, message = "private words").toString()
        assertContains(message, "message=<hidden>")
        for (text in listOf(password, invite, session, message)) {
            for (secret in listOf("my cat", "@b.c", "@y.z", "AbCdEf", "203.0.113.7", "private words")) assertFalse(secret in text, text)
        }
    }

    @Test
    fun temporaryPasswordsPaymentDataEmailPatternsAndIntegrityNoncesAreHidden() {
        assertEquals("TmpPassword(tmpPassword=<hidden>, validUntil=9)", TmpPassword(bytes, 9).toString())
        val credentials = InputPaymentCredentials(data = DataJSON("{\"card\":\"4242\"}")).toString()
        assertEquals("InputPaymentCredentials(save=false, data=<hidden>)", credentials)
        assertEquals("DataJSON(data=<hidden>)", DataJSON("{\"card\":\"4242\"}").toString())
        val email = SentCodeTypeEmailCode(emailPattern = "a***@b.c", length = 6).toString()
        assertContains(email, "emailPattern=<hidden>")
        val firebase = SentCodeTypeFirebaseSms(playIntegrityProjectId = 1, playIntegrityNonce = bytes, length = 5).toString()
        assertContains(firebase, "playIntegrityNonce=<hidden>")
        for (text in listOf(credentials, email, firebase)) {
            for (secret in listOf("4242", "@b.c", "01020304")) assertFalse(secret in text, text)
        }
    }

    @Test
    fun cdnKeysInviteHashesSlugsAndStartParametersAreHidden() {
        // security review 11-18, L22
        val redirect = FileCdnRedirect(2, bytes, byteArrayOf(9, 9, 9, 9), byteArrayOf(8, 8, 8, 8), emptyList()).toString()
        assertEquals("FileCdnRedirect(dcId=2, fileToken=<hidden>, encryptionKey=<hidden>, encryptionIv=<hidden>, fileHashes=[])", redirect)
        assertEquals("ImportChatInvite(hash=<hidden>)", ImportChatInvite("AbCdEf").toString())
        assertEquals("InputInvoiceSlug(slug=<hidden>)", InputInvoiceSlug("g1ftsl0g").toString())
        val start = StartBot(InputUserSelf, InputPeerSelf, 1, "ref_s3cret").toString()
        assertContains(start, "startParam=<hidden>")
        assertFalse("ref_s3cret" in start, start)
        assertEquals("CheckUrlAuthMatchCode(url=<hidden>, matchCode=<hidden>)", CheckUrlAuthMatchCode("https://a.b", "42").toString())
        // a cache hash stays readable
        assertContains(Authorization(hash = 5, deviceModel = "d", platform = "p", systemVersion = "s", apiId = 1, appName = "a", appVersion = "1",
            dateCreated = 1, dateActive = 2, ip = "i", country = "c", region = "r").toString(), "hash=5")
    }
}
