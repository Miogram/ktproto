package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.account.GetPassword
import cn.ellerotta.ktproto.api.functions.auth.CheckPassword
import cn.ellerotta.ktproto.api.functions.auth.ExportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.ExportLoginToken
import cn.ellerotta.ktproto.api.functions.auth.ImportLoginToken
import cn.ellerotta.ktproto.api.functions.auth.ImportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetCdnConfig
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFileHashes
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.functions.upload.ReuploadCdnFile
import cn.ellerotta.ktproto.api.functions.upload.SaveBigFilePart
import cn.ellerotta.ktproto.api.functions.upload.SaveFilePart
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CdnConfig
import cn.ellerotta.ktproto.api.types.CdnPublicKey
import cn.ellerotta.ktproto.api.types.InputCheckPasswordSRP
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputEncryptedFileLocation
import cn.ellerotta.ktproto.api.types.PasswordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow
import cn.ellerotta.ktproto.api.types.SecurePasswordKdfAlgoUnknown
import cn.ellerotta.ktproto.api.types.UpdateLoginToken
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.account.Password
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.ExportedAuthorization
import cn.ellerotta.ktproto.api.types.auth.LoggedOut
import cn.ellerotta.ktproto.api.types.auth.LoginToken
import cn.ellerotta.ktproto.api.types.auth.LoginTokenMigrateTo
import cn.ellerotta.ktproto.api.types.auth.LoginTokenSuccess
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.auth.SentCodeSuccess
import cn.ellerotta.ktproto.api.types.auth.SentCodeTypeApp
import cn.ellerotta.ktproto.api.types.storage.FilePartial
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.crypto.DhChecks
import cn.ellerotta.ktproto.crypto.PasswordSrp
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.toFixedBytes
import cn.ellerotta.ktproto.crypto.unsignedBigInteger
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * several fake dcs that behave like the telegram test servers for the flows the client needs:
 * test phone numbers `99966XYYYY` live on dc X and log in with code XXXXX, other dcs answer
 * `PHONE_MIGRATE_X`; authorizations can be exported and imported, and revoked from elsewhere with
 * [revokeAuthorization]; [fileBytes] is stored on [fileDcId] and other dcs answer `FILE_MIGRATE_X`.
 * with a [password] set, `auth.signIn` answers `SESSION_PASSWORD_NEEDED` and `auth.checkPassword`
 * verifies the srp proof like the real server
 */
public class FakeCluster(
    dcCount: Int = 2,
    fileDcId: Int = dcCount,
    public val password: String? = null,
    public val passwordHint: String? = null,
    fileSize: Int = 1_300_000,
) : AutoCloseable {
    /** the fake dcs, index 0 is dc 1 */
    public val servers: List<FakeTelegramServer> = List(dcCount) { FakeTelegramServer(dcId = it + 1) }

    private val authorizedKeys = ConcurrentHashMap<Long, Long>() // auth key id -> user id
    private val revokedKeys = ConcurrentHashMap<Long, String>() // auth key id -> 401 error

    /** the update boxes of the account, see [FakeUpdates] */
    public val updates: FakeUpdates = FakeUpdates(servers, revoked = { revokedKeys[it] }, account = { authorizedKeys[it] })

    /** the server side of secret chats between the accounts, see [FakeSecretChats] */
    public val secretChats: FakeSecretChats = FakeSecretChats(
        servers,
        account = { authorizedKeys[it] },
        keysOf = { user -> authorizedKeys.filterValues { it == user }.keys },
        uploaded = { id, parts -> uploadedFile(id, parts) },
    ).also { updates.qtsBox = it }

    /** registered push devices and encrypted pushes for them, see [FakePush] */
    public val push: FakePush = FakePush()

    /** contents of the fake document with id [FILE_ID] */
    public val fileBytes: ByteArray = Random(42).nextBytes(fileSize)

    /** dc that stores [fileBytes]; changing it makes the old dc answer `FILE_MIGRATE_X` */
    @Volatile public var fileDcId: Int = fileDcId

    /** file offsets whose first `upload.getFile` fails with `500 INTERNAL` */
    public val failDownloadOffsetsOnce: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** errors the next `upload.getFile` calls of a file offset get, one per call in order, such as `FLOOD_PREMIUM_WAIT_X` */
    public val downloadPartErrors: MutableMap<Long, ConcurrentLinkedQueue<FakeAnswer.Error>> = ConcurrentHashMap()

    /** offsets of the `upload.getFile` calls that returned data, in the order they were answered */
    public val downloadedOffsets: MutableList<Long> = java.util.concurrent.CopyOnWriteArrayList()

    /** limits of the `upload.getFile` calls that returned data, in the order they were answered, each at the index of its offset in [downloadedOffsets] */
    public val downloadedLimits: MutableList<Int> = java.util.concurrent.CopyOnWriteArrayList()

    /** the session_ids that `upload.getFile` calls of the fake document came from */
    public val downloadSessions: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** how long each `upload.getFile` of the fake document takes before it is answered, like a file server reading a part */
    @Volatile public var downloadPartDelayMillis: Long = 0

    /** file offsets whose next `upload.getFile` waits this many milliseconds more, once: a straggler on its connection */
    public val slowDownloadOffsets: MutableMap<Long, Long> = ConcurrentHashMap()

    /**
     * file offsets whose next `upload.getFile` of the fake document waits on the server until its deferred completes, then
     * goes on with the file reference of that moment; the calls behind it on its connection wait as well
     */
    public val heldDownloadOffsets: MutableMap<Long, CompletableDeferred<Unit>> = ConcurrentHashMap()

    private val activeDownloads = AtomicInteger()

    /** the most `upload.getFile` calls of the fake document that were being answered at once */
    public val maxActiveDownloads: AtomicInteger = AtomicInteger()

    /** more documents by id, on every dc, served like [fileBytes] (range rules, [floodGetFileAbove]) without its references, migrations and per-offset knobs */
    public val extraFiles: MutableMap<Long, ByteArray> = ConcurrentHashMap()

    /**
     * the bytes per second the server reckons its `upload.getFile` answers reach the client at, one after another in the order
     * they were given, like the one downlink of a phone (set it to the downlink of the proxy in front): a call counts as in
     * flight ([floodGetFileAbove]) until its answer would have arrived. 0: an answer arrives at once
     */
    @Volatile public var downloadBytesPerSecond: Long = 0

    /**
     * `upload.getFile` calls in flight on one dc past which it answers `FLOOD_WAIT_X` ([floodWaitSeconds]), like the flood
     * control of the real file servers; until the wait is over every `upload.getFile` of the dc gets the rest of it. 0: no limit
     */
    @Volatile public var floodGetFileAbove: Int = 0

    /** the wait [floodGetFileAbove] gives, in seconds */
    @Volatile public var floodWaitSeconds: Int = 1

    /** the `FLOOD_WAIT_X` answers of [floodGetFileAbove]: waits that were given and calls that came while one lasted */
    public val getFileFloods: AtomicInteger = AtomicInteger()

    /** every `upload.getFile` call of the fake documents that reached a dc, flooded ones included */
    public val getFileCalls: AtomicInteger = AtomicInteger()

    // when the reckoned downlink is free again, and when each answer of a dc on it arrives, in nanoseconds; under its own lock
    private val downlink = Any()
    private var downlinkFreeAt = 0L
    private val arrivals = HashMap<Int, ArrayDeque<Long>>()
    private val floodedUntil = ConcurrentHashMap<Int, Long>()

    /** the flood wait for an `upload.getFile` on [dcId] now, or null when it may be answered */
    private fun flood(dcId: Int): FakeAnswer.Error? {
        getFileCalls.incrementAndGet()
        val limit = floodGetFileAbove
        if (limit <= 0) return null
        val now = System.nanoTime()
        val until = floodedUntil[dcId] ?: 0L
        if (until > now) {
            getFileFloods.incrementAndGet()
            return FakeAnswer.Error(420, "FLOOD_WAIT_${(until - now + 999_999_999) / 1_000_000_000}")
        }
        val inFlight = synchronized(downlink) {
            val pending = arrivals.getOrPut(dcId, ::ArrayDeque)
            while (pending.isNotEmpty() && pending.first() <= now) pending.removeFirst()
            pending.size
        }
        if (inFlight < limit) return null
        floodedUntil[dcId] = now + floodWaitSeconds * 1_000_000_000L
        getFileFloods.incrementAndGet()
        return FakeAnswer.Error(420, "FLOOD_WAIT_$floodWaitSeconds")
    }

    /** an answer of [bytes] to an `upload.getFile` on [dcId] goes out: in flight until the reckoned downlink delivered it */
    private fun answered(dcId: Int, bytes: Int) {
        val rate = downloadBytesPerSecond
        if (rate <= 0) return
        synchronized(downlink) {
            val now = System.nanoTime()
            downlinkFreeAt = maxOf(downlinkFreeAt, now) + bytes * 1_000_000_000L / rate
            arrivals.getOrPut(dcId, ::ArrayDeque).addLast(downlinkFreeAt)
        }
    }

    /** the valid `file_reference` of the fake document, empty until [expireFileReference] */
    @Volatile public var fileReference: ByteArray = ByteArray(0)
        private set

    private val expiredReferences = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()

    /** lets the current file reference expire, like the server does after a while; later calls with it get `FILE_REFERENCE_EXPIRED` */
    public fun expireFileReference() {
        expiredReferences += fileReference
        fileReference = Random.nextBytes(16)
    }

    private val uploads = ConcurrentHashMap<Long, ConcurrentHashMap<Int, ByteArray>>()
    private val bigTotals = ConcurrentHashMap<Long, Int>()

    private class LoginTokenState(val token: ByteArray, val authKeyId: Long) {
        @Volatile var userId: Long? = null
        @Volatile var userDc: Int = 0
    }

    private val loginTokens = java.util.concurrent.CopyOnWriteArrayList<LoginTokenState>()

    /** lifetime of the tokens of `auth.exportLoginToken` */
    @Volatile public var loginTokenSeconds: Int = 30

    /** tokens handed out by `auth.exportLoginToken`, oldest first */
    public fun loginTokens(): List<ByteArray> = loginTokens.map { it.token }

    /**
     * another logged in app scans [token]: it is accepted for user [userId] whose account lives
     * on dc [userDc], and every connection gets `updateLoginToken`
     */
    public suspend fun acceptLoginToken(token: ByteArray, userId: Long, userDc: Int) {
        val state = loginTokens.first { it.token.contentEquals(token) }
        state.userDc = userDc
        state.userId = userId
        val now = (System.currentTimeMillis() / 1000).toInt()
        servers.forEach { it.push(UpdateShort(UpdateLoginToken, now)) }
    }

    private fun FakeCall.completeLoginToken(state: LoginTokenState): FakeAnswer {
        val userId = state.userId!!
        loginTokens.remove(state)
        if (password != null) {
            waitingForPassword[authKeyId] = userId
            return FakeAnswer.Error(401, "SESSION_PASSWORD_NEEDED")
        }
        authorize(authKeyId, userId)
        return FakeAnswer.Result(LoginTokenSuccess(Authorization(user = fakeUser(userId, "99966"))))
    }

    /** upload part numbers that fail once with `500 INTERNAL` */
    public val failUploadPartsOnce: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /** errors the next `upload.saveFilePart` calls of a part number get, one per call in order, such as `-503 Timeout` or `FLOOD_PREMIUM_WAIT_X` */
    public val uploadPartErrors: MutableMap<Int, ConcurrentLinkedQueue<FakeAnswer.Error>> = ConcurrentHashMap()

    /** how often `upload.saveFilePart` or `upload.saveBigFilePart` of each file id and part number reached the server */
    public val uploadPartCalls: MutableMap<Pair<Long, Int>, Int> = ConcurrentHashMap()

    /**
     * part numbers whose next `upload.saveFilePart` waits on the server until its deferred completes, then goes on; the calls
     * behind it on its connection wait as well, the server running a connection's calls in order
     */
    public val heldUploadParts: MutableMap<Int, CompletableDeferred<Unit>> = ConcurrentHashMap()

    /** the session_ids that stored upload parts came from */
    public val uploadSessions: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** the parts uploaded as [fileId], by part number */
    public fun uploadedParts(fileId: Long): Map<Int, ByteArray> = uploads[fileId].orEmpty().toSortedMap()

    /**
     * the file uploaded as [fileId] in [parts] parts, or null if a part is missing or a part
     * other than the last breaks the size rules (a multiple of 1 kb dividing 512 kb, all equal)
     */
    public fun uploadedFile(fileId: Long, parts: Int): ByteArray? {
        val stored = uploads[fileId] ?: return null
        if ((0 until parts).any { !stored.containsKey(it) } || stored.size != parts) return null
        val sizes = (0 until parts - 1).map { stored.getValue(it).size }.toSet()
        if (sizes.size > 1 || sizes.any { it % 1024 != 0 || UPLOAD_PART_MAX % it != 0 }) return null
        val out = java.io.ByteArrayOutputStream()
        (0 until parts).forEach { out.write(stored.getValue(it)) }
        return out.toByteArray()
    }

    /**
     * whether `auth.logOut` hands out a `future_auth_token`; the user's next `auth.sendCode` with it in `logout_tokens` logs in
     * without a code (`auth.sentCodeSuccess`), or asks for the password alone, and uses the token up
     * (https://core.telegram.org/api/auth#future-auth-tokens)
     */
    @Volatile public var futureAuthTokens: Boolean = false

    private val futureTokens = ConcurrentHashMap<String, Long>() // token -> user id
    private val exportTokens = ConcurrentHashMap<String, Long>()
    private val waitingForPassword = ConcurrentHashMap<Long, Long>() // auth key id -> user id
    private val srpSessions = ConcurrentHashMap<Long, BigInteger>() // srp_id -> b
    private val prime = DhChecks.KNOWN_SAFE_PRIME.toFixedBytes(256)
    private val salt1 = Random(1).nextBytes(40)
    private val salt2 = Random(2).nextBytes(16)
    private val verifier by lazy {
        unsignedBigInteger(PasswordSrp.verifier(PasswordSrp.passwordHash(password!!.encodeToByteArray(), salt1, salt2), G, prime))
    }
    private val algo get() = PasswordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow(salt1, salt2, G, prime)

    init {
        servers.forEach { server ->
            server.otherDcs += servers.filter { it !== server }
            install(server)
            push.install(server.rpc, { authorizedKeys[it] }) { unauthorized() }
            updates.install(server)
            secretChats.install(server)
        }
    }

    /** the server of dc [id] */
    public fun dc(id: Int): FakeTelegramServer = servers[id - 1]

    /** the network is gone: every dc refuses new connections (a connect fails) and closes its open ones until [restore] */
    public fun cut() {
        servers.forEach {
            it.refusing = true
            it.dropConnections()
        }
    }

    /** the network is back after [cut]: the dcs accept connections again */
    public fun restore() {
        servers.forEach { it.refusing = false }
    }

    /** client connections every dc accepted so far, closed ones included */
    public fun connectionsAccepted(): Int = servers.sumOf { it.connectionsAccepted() }

    /** true if the key [authKeyId] is logged in */
    public fun isAuthorized(authKeyId: Long): Boolean = authorizedKeys.containsKey(authKeyId)

    /**
     * ends the authorization of [userId] on the server, like `account.resetAuthorization` from
     * another device or a deleted account: its keys (only those of dc [dcId] when given) answer
     * `401 error` until they log in again; `AUTH_KEY_DUPLICATED` comes as `406`, as telegram ends
     * an authorization used by two main sessions at once (https://core.telegram.org/api/errors#406-not-acceptable)
     */
    public fun revokeAuthorization(userId: Long, error: String = "AUTH_KEY_UNREGISTERED", dcId: Int? = null) {
        val keys = authorizedKeys.filterValues { it == userId }.keys.filter { dcId == null || dc(dcId).authKeys.containsKey(it) }
        keys.forEach {
            revokedKeys[it] = error
            authorizedKeys.remove(it)
        }
    }

    private fun authorize(authKeyId: Long, userId: Long) {
        revokedKeys.remove(authKeyId)
        authorizedKeys[authKeyId] = userId
    }

    private fun FakeCall.unauthorized() = revocation(revokedKeys[authKeyId] ?: "AUTH_KEY_UNREGISTERED")

    private fun fakeUser(id: Long, phone: String) =
        User(self = true, id = id, accessHash = id * 7, firstName = "Test", lastName = "User $id", phone = phone)

    private fun install(server: FakeTelegramServer) {
        val rpc = server.rpc
        rpc.on(SendCode.CONSTRUCTOR_ID) { request ->
            val call = SendCode.decode(request)
            val dc = phoneDc(call.phoneNumber) ?: return@on FakeAnswer.Error(400, "PHONE_NUMBER_INVALID")
            if (dc != server.dcId) return@on FakeAnswer.Error(303, "PHONE_MIGRATE_$dc")
            val userId = call.phoneNumber.takeLast(4).toLong() + 1000
            if (call.settings.logoutTokens.orEmpty().any { futureTokens.remove(it.decodeToString(), userId) }) {
                if (password != null) {
                    waitingForPassword[authKeyId] = userId
                    return@on FakeAnswer.Error(401, "SESSION_PASSWORD_NEEDED")
                }
                authorize(authKeyId, userId)
                return@on FakeAnswer.Result(SentCodeSuccess(Authorization(user = fakeUser(userId, call.phoneNumber))))
            }
            FakeAnswer.Result(SentCode(type = SentCodeTypeApp(length = 5), phoneCodeHash = "hash-${call.phoneNumber}"))
        }
        rpc.on(SignIn.CONSTRUCTOR_ID) { request ->
            val call = SignIn.decode(request)
            val dc = phoneDc(call.phoneNumber) ?: return@on FakeAnswer.Error(400, "PHONE_NUMBER_INVALID")
            if (dc != server.dcId) return@on FakeAnswer.Error(303, "USER_MIGRATE_$dc")
            if (call.phoneCodeHash != "hash-${call.phoneNumber}") return@on FakeAnswer.Error(400, "PHONE_CODE_EXPIRED")
            if (call.phoneCode != dc.toString().repeat(5)) return@on FakeAnswer.Error(400, "PHONE_CODE_INVALID")
            val userId = call.phoneNumber.takeLast(4).toLong() + 1000
            if (password != null) {
                waitingForPassword[authKeyId] = userId
                return@on FakeAnswer.Error(401, "SESSION_PASSWORD_NEEDED")
            }
            authorize(authKeyId, userId)
            FakeAnswer.Result(Authorization(user = fakeUser(userId, call.phoneNumber)))
        }
        rpc.on(GetPassword.CONSTRUCTOR_ID) {
            val newAlgo = algo
            if (password == null) {
                return@on FakeAnswer.Result(Password(newAlgo = newAlgo, newSecureAlgo = SecurePasswordKdfAlgoUnknown, secureRandom = Random.nextBytes(32)))
            }
            val b = unsignedBigInteger(Random.nextBytes(256))
            val pBig = unsignedBigInteger(prime)
            val gB = PasswordSrp.multiplier(G, prime).multiply(verifier).add(BigInteger.valueOf(G.toLong()).modPow(b, pBig)).mod(pBig)
            val srpId = Random.nextLong()
            srpSessions[srpId] = b
            FakeAnswer.Result(
                Password(
                    hasPassword = true,
                    currentAlgo = newAlgo,
                    srpB = gB.toFixedBytes(256),
                    srpId = srpId,
                    hint = passwordHint,
                    newAlgo = newAlgo,
                    newSecureAlgo = SecurePasswordKdfAlgoUnknown,
                    secureRandom = Random.nextBytes(32),
                ),
            )
        }
        rpc.on(CheckPassword.CONSTRUCTOR_ID) { request ->
            val check = CheckPassword.decode(request).password as? InputCheckPasswordSRP
                ?: return@on FakeAnswer.Error(400, "PASSWORD_HASH_INVALID")
            val b = srpSessions.remove(check.srpId) ?: return@on FakeAnswer.Error(400, "SRP_ID_INVALID")
            val userId = waitingForPassword[authKeyId] ?: return@on FakeAnswer.Error(400, "PASSWORD_HASH_INVALID")
            val pBig = unsignedBigInteger(prime)
            val gB = PasswordSrp.multiplier(G, prime).multiply(verifier).add(BigInteger.valueOf(G.toLong()).modPow(b, pBig)).mod(pBig)
            val gBBytes = gB.toFixedBytes(256)
            val gA = unsignedBigInteger(check.A)
            val u = PasswordSrp.scrambler(check.A, gBBytes)
            val s = gA.multiply(verifier.modPow(u, pBig)).mod(pBig).modPow(b, pBig)
            val expected = PasswordSrp.proof(G, prime, salt1, salt2, check.A, gBBytes, s)
            if (!constantTimeEquals(expected, check.M1)) return@on FakeAnswer.Error(400, "PASSWORD_HASH_INVALID")
            waitingForPassword.remove(authKeyId)
            authorize(authKeyId, userId)
            FakeAnswer.Result(Authorization(user = fakeUser(userId, "99966")))
        }
        rpc.on(GetUsers.CONSTRUCTOR_ID) {
            val userId = authorizedKeys[authKeyId] ?: return@on unauthorized()
            val w = TlWriter()
            w.writeVector(listOf(fakeUser(userId, "99966"))) { it.serialize(this) }
            FakeAnswer.Raw(w.toByteArray())
        }
        rpc.on(ExportAuthorization.CONSTRUCTOR_ID) {
            val userId = authorizedKeys[authKeyId] ?: return@on unauthorized()
            val token = "token-${Random.nextLong()}"
            exportTokens[token] = userId
            FakeAnswer.Result(ExportedAuthorization(id = userId, bytes = token.encodeToByteArray()))
        }
        rpc.on(ImportAuthorization.CONSTRUCTOR_ID) { request ->
            val call = ImportAuthorization.decode(request)
            val userId = exportTokens.remove(call.bytes.decodeToString())
            if (userId == null || userId != call.id) return@on FakeAnswer.Error(400, "AUTH_BYTES_INVALID")
            authorize(authKeyId, userId)
            FakeAnswer.Result(Authorization(user = fakeUser(userId, "")))
        }
        rpc.on(LogOut.CONSTRUCTOR_ID) {
            val userId = authorizedKeys.remove(authKeyId)
            val token = if (futureAuthTokens && userId != null) "future-${Random.nextLong()}".also { futureTokens[it] = userId } else null
            FakeAnswer.Result(LoggedOut(futureAuthToken = token?.encodeToByteArray()))
        }
        rpc.on(ExportLoginToken.CONSTRUCTOR_ID) {
            val accepted = loginTokens.lastOrNull { it.authKeyId == authKeyId && it.userId != null }
            when {
                accepted == null -> {
                    val token = Random.nextBytes(16)
                    loginTokens += LoginTokenState(token, authKeyId)
                    val expires = (System.currentTimeMillis() / 1000).toInt() + loginTokenSeconds
                    FakeAnswer.Result(LoginToken(expires = expires, token = token))
                }
                accepted.userDc != server.dcId -> FakeAnswer.Result(LoginTokenMigrateTo(dcId = accepted.userDc, token = accepted.token))
                else -> completeLoginToken(accepted)
            }
        }
        rpc.on(ImportLoginToken.CONSTRUCTOR_ID) { request ->
            val token = ImportLoginToken.decode(request).token
            val state = loginTokens.firstOrNull { it.token.contentEquals(token) && it.userId != null && it.userDc == server.dcId }
                ?: return@on FakeAnswer.Error(400, "AUTH_TOKEN_INVALID")
            completeLoginToken(state)
        }
        rpc.on(SaveFilePart.CONSTRUCTOR_ID) { request ->
            val call = SaveFilePart.decode(request)
            savePart(call.fileId, call.filePart, null, call.bytes)
        }
        rpc.on(SaveBigFilePart.CONSTRUCTOR_ID) { request ->
            val call = SaveBigFilePart.decode(request)
            savePart(call.fileId, call.filePart, call.fileTotalParts, call.bytes)
        }
        rpc.on(GetFile.CONSTRUCTOR_ID) { request ->
            val call = GetFile.decode(request)
            if (!authorizedKeys.containsKey(authKeyId)) return@on unauthorized()
            (call.location as? InputEncryptedFileLocation)?.let { return@on with(secretChats) { download(it, call.offset, call.limit, call.precise) } }
            val location = call.location as? InputDocumentFileLocation ?: return@on FakeAnswer.Error(400, "LOCATION_INVALID")
            val extra = extraFiles[location.id]
            if (location.id != FILE_ID && extra == null) return@on FakeAnswer.Error(400, "FILE_ID_INVALID")
            flood(server.dcId)?.let { return@on it }
            if (extra != null) {
                fileRangeError(call.offset, call.limit, call.precise)?.let { return@on FakeAnswer.Error(400, it) }
                val start = minOf(call.offset, extra.size.toLong()).toInt()
                val bytes = extra.copyOfRange(start, minOf(start + call.limit, extra.size))
                answered(server.dcId, bytes.size)
                return@on FakeAnswer.Result(File(type = FilePartial, mtime = 0, bytes = bytes))
            }
            downloadSessions += sessionId
            val active = activeDownloads.incrementAndGet()
            maxActiveDownloads.accumulateAndGet(active) { a, b -> maxOf(a, b) }
            try {
                if (downloadPartDelayMillis > 0) delay(downloadPartDelayMillis)
                slowDownloadOffsets.remove(call.offset)?.let { delay(it) }
                heldDownloadOffsets.remove(call.offset)?.await()
                if (server.dcId != fileDcId) return@on FakeAnswer.Error(303, "FILE_MIGRATE_$fileDcId")
                if (!location.fileReference.contentEquals(fileReference)) {
                    val expired = expiredReferences.any { it.contentEquals(location.fileReference) }
                    return@on FakeAnswer.Error(400, if (expired) "FILE_REFERENCE_EXPIRED" else "FILE_REFERENCE_INVALID")
                }
                fileRangeError(call.offset, call.limit, call.precise)?.let { return@on FakeAnswer.Error(400, it) }
                if (failDownloadOffsetsOnce.remove(call.offset)) return@on FakeAnswer.Error(500, "INTERNAL")
                downloadPartErrors[call.offset]?.poll()?.let { return@on it }
                val cdn = cdn
                if (call.cdnSupported && cdn != null) return@on FakeAnswer.Result(cdn.redirect())
                val start = minOf(call.offset, fileBytes.size.toLong()).toInt()
                val end = minOf(start + call.limit, fileBytes.size)
                // together, so two connections answering at once cannot pair one call's offset with the other's limit
                synchronized(downloadedOffsets) {
                    downloadedOffsets += call.offset
                    downloadedLimits += call.limit
                }
                val bytes = fileBytes.copyOfRange(start, end)
                answered(server.dcId, bytes.size)
                FakeAnswer.Result(File(type = FilePartial, mtime = 0, bytes = bytes))
            } finally {
                activeDownloads.decrementAndGet()
            }
        }
        rpc.on(GetCdnConfig.CONSTRUCTOR_ID) {
            val keys = cdn?.let { listOf(CdnPublicKey(FakeCdn.DC_ID, it.serverKey.pem())) }.orEmpty()
            FakeAnswer.Result(CdnConfig(keys))
        }
        rpc.on(ReuploadCdnFile.CONSTRUCTOR_ID) { request ->
            val call = ReuploadCdnFile.decode(request)
            if (!authorizedKeys.containsKey(authKeyId)) return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            cdn?.reupload(call.fileToken, call.requestToken) ?: FakeAnswer.Error(400, "FILE_TOKEN_INVALID")
        }
        rpc.on(GetCdnFileHashes.CONSTRUCTOR_ID) { request ->
            val call = GetCdnFileHashes.decode(request)
            if (!authorizedKeys.containsKey(authKeyId)) return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            cdn?.hashesFrom(call.fileToken, call.offset) ?: FakeAnswer.Error(400, "FILE_TOKEN_INVALID")
        }
    }

    /** the cdn dc, after [enableCdn] */
    @Volatile public var cdn: FakeCdn? = null
        private set

    /**
     * starts the cdn dc and announces it; from now on `upload.getFile` with `cdn_supported`
     * answers `upload.fileCdnRedirect` to it
     */
    @Synchronized
    public fun enableCdn(): FakeCdn = cdn ?: FakeCdn(fileBytes).also { created ->
        servers.forEach { it.otherDcs += created.server }
        cdn = created
    }

    private suspend fun FakeCall.savePart(fileId: Long, part: Int, total: Int?, bytes: ByteArray): FakeAnswer {
        uploadPartCalls.merge(fileId to part, 1, Int::plus)
        heldUploadParts.remove(part)?.await()
        if (!authorizedKeys.containsKey(authKeyId)) return unauthorized()
        if (part < 0 || part >= MAX_PARTS || (total != null && part >= total)) return FakeAnswer.Error(400, "FILE_PART_INVALID")
        if (bytes.size > UPLOAD_PART_MAX) return FakeAnswer.Error(400, "FILE_PART_TOO_BIG")
        if (bytes.isEmpty()) return FakeAnswer.Error(400, "FILE_PART_EMPTY")
        if (total != null && bigTotals.putIfAbsent(fileId, total).let { it != null && it != total }) {
            return FakeAnswer.Error(400, "FILE_PARTS_INVALID")
        }
        if (failUploadPartsOnce.remove(part)) return FakeAnswer.Error(500, "INTERNAL")
        uploadPartErrors[part]?.poll()?.let { return it }
        uploads.getOrPut(fileId) { ConcurrentHashMap() }[part] = bytes
        uploadSessions += sessionId
        val w = TlWriter()
        w.writeBool(true)
        return FakeAnswer.Raw(w.toByteArray())
    }

    private fun phoneDc(phone: String): Int? {
        val digits = phone.filter { it.isDigit() }
        if (!digits.startsWith("99966") || digits.length != 10) return null
        return digits[5].digitToInt().takeIf { it in 1..servers.size }
    }

    override fun close() {
        secretChats.close()
        servers.forEach { it.close() }
        cdn?.close()
    }

    public companion object {
        /** id of the fake document */
        public const val FILE_ID: Long = 777L

        private const val G = 3
        private const val UPLOAD_PART_MAX = 512 * 1024
        private const val MAX_PARTS = 4000
    }
}

/** the answer to a call of a key whose authorization ended with [error]: `406` for `AUTH_KEY_DUPLICATED`, else `401` */
internal fun revocation(error: String): FakeAnswer.Error = FakeAnswer.Error(if (error == "AUTH_KEY_DUPLICATED") 406 else 401, error)

/** the error the server gives for a file range that breaks the rules of `upload.getFile` and `upload.getCdnFile`, or null */
internal fun fileRangeError(offset: Long, limit: Int, precise: Boolean): String? {
    val unit = if (precise) 1024 else 4096
    return when {
        offset < 0 || offset % unit != 0L -> "OFFSET_INVALID"
        limit <= 0 || limit % unit != 0 -> "LIMIT_INVALID"
        precise && limit > MEGABYTE -> "LIMIT_INVALID"
        !precise && MEGABYTE % limit != 0 -> "LIMIT_INVALID"
        offset / MEGABYTE != (offset + limit - 1) / MEGABYTE -> "LIMIT_INVALID"
        else -> null
    }
}

private const val MEGABYTE = 1024 * 1024
