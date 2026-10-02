package cn.ellerotta.ktproto.integration

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.auth.SignUp
import cn.ellerotta.ktproto.api.functions.messages.GetDialogs
import cn.ellerotta.ktproto.api.functions.messages.GetHistory
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.functions.photos.UploadProfilePhoto
import cn.ellerotta.ktproto.api.functions.upload.SaveFilePart
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.InputPeerEmpty
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.Photo
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.AuthorizationSignUpRequired
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.messages.ChannelMessages
import cn.ellerotta.ktproto.api.types.messages.Dialogs
import cn.ellerotta.ktproto.api.types.messages.DialogsSlice
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.api.types.messages.MessagesSlice
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.downloadProfilePhoto
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** the public client against the telegram test servers; needs api credentials */
class ClientIT {
    @Test
    fun configGzipAndPhoneMigration() = runBlocking {
        val (apiId, apiHash) = Credentials.require()
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
        val logger = cn.ellerotta.ktproto.session.ProtocolLogger { log += it; printLogger.log(it) }
        val client = TelegramClient(ClientConfig(apiId = apiId, apiHash = apiHash, testMode = true, logger = logger))
        withTimeout(120_000) {
            val config = client.connect()
            println("help.getConfig: this_dc=${config.thisDc}, test_mode=${config.testMode}, dcs=${config.dcOptions.map { it.id }.distinct().sorted()}")
            assertTrue(config.testMode)
            assertEquals(2, client.homeDcId)

            val nearest = client.invoke(cn.ellerotta.ktproto.api.functions.help.GetNearestDc)
            println("help.getNearestDc: $nearest")

            val countries = client.invoke(cn.ellerotta.ktproto.api.functions.help.GetCountriesList(langCode = "en", hash = 0))
            val list = assertIs<cn.ellerotta.ktproto.api.types.help.CountriesList>(countries)
            println("help.getCountriesList: ${list.countries.size} countries")
            assertTrue(list.countries.size > 100)
            println("gzip_packed results seen: ${log.count { it.contains("gzip_packed") }}")

            // a number of test dc 3 sent to dc 2 answers PHONE_MIGRATE_3 (https://core.telegram.org/api/datacenter)
            val phone = "999663${Random.nextInt(1000, 9999)}"
            val sent = client.invoke(SendCode(phone, apiId, apiHash, CodeSettings()))
            println("auth.sendCode $phone: $sent, home dc ${client.homeDcId}")
            assertEquals(3, client.homeDcId)
            assertTrue(log.any { it.contains("PHONE_MIGRATE_3") })
        }
        client.close()
    }

    @Test
    fun loginMessagesAndFiles() = runBlocking {
        val (apiId, apiHash) = Credentials.require()
        val client = TelegramClient(ClientConfig(apiId = apiId, apiHash = apiHash, testMode = true, logger = printLogger))
        withTimeout(180_000) {
            client.connect()

            // test numbers 99966XYYYY live on dc X and always get code XXXXX (https://core.telegram.org/api/auth)
            val dc = 2
            val phone = "99966$dc${Random.nextInt(1000, 9999)}"
            val sent = assertIs<SentCode>(client.invoke(SendCode(phone, apiId, apiHash, CodeSettings())))
            val code = dc.toString().repeat(5)
            val signIn = try {
                client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = code))
            } catch (e: cn.ellerotta.ktproto.session.RpcException) {
                // the published sample api ids are limited by the server; see docs/NOTES.md
                org.junit.jupiter.api.Assumptions.assumeTrue(e.errorMessage != "PHONE_CODE_INVALID", "test server rejected code $code: ${e.errorMessage}")
                throw e
            }
            val authorization = when (val result = signIn) {
                is Authorization -> result
                is AuthorizationSignUpRequired -> assertIs<Authorization>(
                    client.invoke(SignUp(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, firstName = "ktproto", lastName = "test")),
                )
            }
            println("logged in as ${authorization.user}")
            assertEquals(dc, client.homeDcId)

            val text = "ktproto integration test ${System.currentTimeMillis()}"
            val updates = client.invoke(SendMessage(peer = InputPeerSelf, message = text, randomId = Random.nextLong()))
            println("messages.sendMessage: $updates")

            val history = client.invoke(GetHistory(InputPeerSelf, 0, 0, 0, 10, 0, 0, 0))
            val messages = when (history) {
                is Messages -> history.messages
                is MessagesSlice -> history.messages
                is ChannelMessages -> history.messages
                else -> emptyList()
            }
            assertTrue(messages.any { (it as? Message)?.message == text }, "sent message is in saved messages")

            val dialogs = client.invoke(GetDialogs(offsetDate = 0, offsetId = 0, offsetPeer = InputPeerEmpty, limit = 20, hash = 0))
            val count = when (dialogs) {
                is Dialogs -> dialogs.dialogs.size
                is DialogsSlice -> dialogs.dialogs.size
                else -> 0
            }
            println("messages.getDialogs: $count dialogs")
            assertTrue(count >= 1)

            // upload a small photo as profile photo and download it back through the client
            val jpeg = ByteArrayOutputStream().also {
                val image = BufferedImage(160, 160, BufferedImage.TYPE_INT_RGB)
                for (x in 0 until 160) for (y in 0 until 160) image.setRGB(x, y, (x * 1601 + y * 97) and 0xFFFFFF)
                ImageIO.write(image, "jpg", it)
            }.toByteArray()
            val fileId = Random.nextLong()
            assertTrue(client.invoke(SaveFilePart(fileId = fileId, filePart = 0, bytes = jpeg)))
            val uploaded = client.invoke(UploadProfilePhoto(file = InputFile(fileId, 1, "photo.jpg", "")))
            val photo = assertIs<Photo>(uploaded.photo)
            println("profile photo ${photo.id} on dc ${photo.dcId}")
            val parts = client.downloadProfilePhoto(InputPeerSelf, photo.id, photo.dcId, big = true).toList()
            val size = parts.sumOf { it.bytes.size }
            println("downloaded profile photo: $size bytes in ${parts.size} part(s)")
            assertTrue(size > 0)
        }
        client.close()
    }
}
