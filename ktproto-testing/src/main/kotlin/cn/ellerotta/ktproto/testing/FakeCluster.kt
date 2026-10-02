package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.auth.ExportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.ImportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.ExportedAuthorization
import cn.ellerotta.ktproto.api.types.auth.LoggedOut
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.auth.SentCodeTypeApp
import cn.ellerotta.ktproto.api.types.storage.FilePartial
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.tl.TlWriter
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * several fake dcs that behave like the telegram test servers for the flows the client needs:
 * test phone numbers `99966XYYYY` live on dc X and log in with code XXXXX, other dcs answer
 * `PHONE_MIGRATE_X`; authorizations can be exported and imported; [fileBytes] is stored on
 * [fileDcId] and other dcs answer `FILE_MIGRATE_X`
 */
public class FakeCluster(dcCount: Int = 2, public val fileDcId: Int = dcCount) : AutoCloseable {
    /** the fake dcs, index 0 is dc 1 */
    public val servers: List<FakeTelegramServer> = List(dcCount) { FakeTelegramServer(dcId = it + 1) }

    /** contents of the fake document with id [FILE_ID] */
    public val fileBytes: ByteArray = Random(42).nextBytes(1_300_000)

    private val authorizedKeys = ConcurrentHashMap<Long, Long>() // auth key id -> user id
    private val exportTokens = ConcurrentHashMap<String, Long>()

    init {
        servers.forEach { server ->
            server.otherDcs += servers.filter { it !== server }
            install(server)
        }
    }

    /** the server of dc [id] */
    public fun dc(id: Int): FakeTelegramServer = servers[id - 1]

    /** true if the key [authKeyId] is logged in */
    public fun isAuthorized(authKeyId: Long): Boolean = authorizedKeys.containsKey(authKeyId)

    private fun fakeUser(id: Long, phone: String) =
        User(self = true, id = id, accessHash = id * 7, firstName = "Test", lastName = "User $id", phone = phone)

    private fun install(server: FakeTelegramServer) {
        val rpc = server.rpc
        rpc.on(SendCode.CONSTRUCTOR_ID) { request ->
            val call = SendCode.decode(request)
            val dc = phoneDc(call.phoneNumber) ?: return@on FakeAnswer.Error(400, "PHONE_NUMBER_INVALID")
            if (dc != server.dcId) return@on FakeAnswer.Error(303, "PHONE_MIGRATE_$dc")
            FakeAnswer.Result(SentCode(type = SentCodeTypeApp(length = 5), phoneCodeHash = "hash-${call.phoneNumber}"))
        }
        rpc.on(SignIn.CONSTRUCTOR_ID) { request ->
            val call = SignIn.decode(request)
            val dc = phoneDc(call.phoneNumber) ?: return@on FakeAnswer.Error(400, "PHONE_NUMBER_INVALID")
            if (dc != server.dcId) return@on FakeAnswer.Error(303, "USER_MIGRATE_$dc")
            if (call.phoneCodeHash != "hash-${call.phoneNumber}") return@on FakeAnswer.Error(400, "PHONE_CODE_EXPIRED")
            if (call.phoneCode != dc.toString().repeat(5)) return@on FakeAnswer.Error(400, "PHONE_CODE_INVALID")
            val userId = call.phoneNumber.takeLast(4).toLong() + 1000
            authorizedKeys[authKeyId] = userId
            FakeAnswer.Result(Authorization(user = fakeUser(userId, call.phoneNumber)))
        }
        rpc.on(GetUsers.CONSTRUCTOR_ID) {
            val userId = authorizedKeys[authKeyId] ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            val w = TlWriter()
            w.writeVector(listOf(fakeUser(userId, "99966"))) { it.serialize(this) }
            FakeAnswer.Raw(w.toByteArray())
        }
        rpc.on(ExportAuthorization.CONSTRUCTOR_ID) {
            val userId = authorizedKeys[authKeyId] ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            val token = "token-${Random.nextLong()}"
            exportTokens[token] = userId
            FakeAnswer.Result(ExportedAuthorization(id = userId, bytes = token.encodeToByteArray()))
        }
        rpc.on(ImportAuthorization.CONSTRUCTOR_ID) { request ->
            val call = ImportAuthorization.decode(request)
            val userId = exportTokens.remove(call.bytes.decodeToString())
            if (userId == null || userId != call.id) return@on FakeAnswer.Error(400, "AUTH_BYTES_INVALID")
            authorizedKeys[authKeyId] = userId
            FakeAnswer.Result(Authorization(user = fakeUser(userId, "")))
        }
        rpc.on(LogOut.CONSTRUCTOR_ID) {
            authorizedKeys.remove(authKeyId)
            FakeAnswer.Result(LoggedOut())
        }
        rpc.on(GetFile.CONSTRUCTOR_ID) { request ->
            val call = GetFile.decode(request)
            if (!authorizedKeys.containsKey(authKeyId)) return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            val location = call.location as? InputDocumentFileLocation ?: return@on FakeAnswer.Error(400, "LOCATION_INVALID")
            if (location.id != FILE_ID) return@on FakeAnswer.Error(400, "FILE_ID_INVALID")
            if (server.dcId != fileDcId) return@on FakeAnswer.Error(303, "FILE_MIGRATE_$fileDcId")
            if (call.offset % 4096 != 0L || call.limit % 4096 != 0 || (1 shl 20) % call.limit != 0) {
                return@on FakeAnswer.Error(400, "LIMIT_INVALID")
            }
            val start = minOf(call.offset, fileBytes.size.toLong()).toInt()
            val end = minOf(start + call.limit, fileBytes.size)
            FakeAnswer.Result(File(type = FilePartial, mtime = 0, bytes = fileBytes.copyOfRange(start, end)))
        }
    }

    private fun phoneDc(phone: String): Int? {
        val digits = phone.filter { it.isDigit() }
        if (!digits.startsWith("99966") || digits.length != 10) return null
        return digits[5].digitToInt().takeIf { it in 1..servers.size }
    }

    override fun close() {
        servers.forEach { it.close() }
    }

    public companion object {
        /** id of the fake document */
        public const val FILE_ID: Long = 777L
    }
}
