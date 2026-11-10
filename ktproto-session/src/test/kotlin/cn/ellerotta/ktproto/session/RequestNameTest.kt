package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.InvokeWithoutUpdates
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.bots.InvokeWebViewCustomMethod
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.messages.GetInlineBotResults
import cn.ellerotta.ktproto.api.types.ChatInviteExported
import cn.ellerotta.ktproto.api.types.DataJSON
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputUserSelf
import kotlin.test.Test
import kotlin.test.assertEquals

/** the default request log must not carry codes, hashes or user text */
class RequestNameTest {
    @Test
    fun fieldsAreDropped() {
        val signIn = SignIn(phoneNumber = "9996621234", phoneCodeHash = "secret-hash", phoneCode = "22222")
        assertEquals("SignIn", requestName(signIn.toString()))
        assertEquals("GetConfig", requestName(GetConfig.toString()))
    }

    @Test
    fun wrappersAreUnwrapped() {
        val init = InitConnection(
            apiId = 1,
            deviceModel = "device",
            systemVersion = "os",
            appVersion = "1",
            systemLangCode = "en",
            langPack = "",
            langCode = "en",
            query = SignIn("9996621234", "secret-hash", "22222"),
        )
        val name = requestName(InvokeWithLayer(LAYER, init).toString())
        assertEquals("InvokeWithLayer > InitConnection > SignIn", name)
    }

    @Test
    fun aQueryFieldOfANormalFunctionIsNotFollowed() {
        val call = GetInlineBotResults(InputUserSelf, InputPeerSelf, query = "Private words", offset = "")
        assertEquals("GetInlineBotResults", requestName(call.toString()))
    }

    @Test
    fun onlyTheKnownWrappersAreFollowed() {
        // named like a wrapper, but its query= is inside the json of a mini app
        val call = InvokeWebViewCustomMethod(InputUserSelf, "getData", DataJSON("{\"query=private words\"}"))
        assertEquals("InvokeWebViewCustomMethod", requestName(call.toString()))
        // the same as text, whichever fields generated toString hides
        val text = "InvokeWebViewCustomMethod(bot=InputUserSelf, customMethod=getData, params=DataJSON(data={\"query=private words\"}))"
        assertEquals("InvokeWebViewCustomMethod", requestName(text))
        assertEquals("InvokeWithLayer > InvokeWebViewCustomMethod", requestName(InvokeWithLayer(LAYER, call).toString()))
        assertEquals("InvokeWithoutUpdates > GetConfig", requestName(InvokeWithoutUpdates(GetConfig).toString()))
    }

    @Test
    fun resultsShowTheirConstructorOnly() {
        val invite = ChatInviteExported(link = "https://t.me/+secret", adminId = 1, date = 2)
        assertEquals("ChatInviteExported", resultName(invite))
        assertEquals("vector of 2", resultName(listOf(invite, invite)))
        assertEquals("true", resultName(true))
        assertEquals("null", resultName(null))
        assertEquals("String", resultName("private words"))
    }
}
