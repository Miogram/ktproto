import cn.ellerotta.ktproto.KtprotoVersion
import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.runBlocking

// resolves ktproto from maven local only and logs in on the fake dcs
fun main() = runBlocking {
    FakeCluster().use { cluster ->
        val client = TelegramClient(
            ClientConfig(
                apiId = 1,
                apiHash = "hash",
                testMode = true,
                dcs = cluster.servers.map { it.address },
                serverKeys = listOf(FakeServerKey.shared.publicKey),
            ),
        )
        val config = client.connect()
        val phone = "9996621234"
        val sent = client.invoke(SendCode(phone, 1, "hash", CodeSettings())) as SentCode
        client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
        println("consumer ok: ktproto ${KtprotoVersion.NAME}, layer $LAYER, dc ${config.thisDc}, user ${client.userId}")
        client.close()
    }
}
