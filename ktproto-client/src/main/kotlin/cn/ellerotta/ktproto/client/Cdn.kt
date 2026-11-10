package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.help.GetCdnConfig
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFile
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFileHashes
import cn.ellerotta.ktproto.api.functions.upload.ReuploadCdnFile
import cn.ellerotta.ktproto.api.types.FileHash
import cn.ellerotta.ktproto.api.types.upload.CdnFile
import cn.ellerotta.ktproto.api.types.upload.CdnFileReuploadNeeded
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import cn.ellerotta.ktproto.crypto.AesCtr
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.ConnectionInit
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.SessionClosedException
import cn.ellerotta.ktproto.session.TransportErrorException
import cn.ellerotta.ktproto.tl.TlFunction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** a cdn answer failed a check; the download goes back to the master dc */
internal class CdnCheckException(message: String) : MtProtoException(message)

/**
 * the parts of one file redirected to a cdn dc by `upload.fileCdnRedirect`: fetched with
 * `upload.getCdnFile`, decrypted with aes-256-ctr and checked against the sha-256 hashes from
 * the master dc [masterDc] before they are returned
 *
 * see https://core.telegram.org/cdn
 */
internal class CdnDownload(
    private val client: TelegramClient,
    private val redirect: FileCdnRedirect,
    private val masterDc: Int,
) {
    private val hashes = ConcurrentHashMap<Long, FileHash>()

    init {
        add(redirect.fileHashes)
    }

    private fun add(more: List<FileHash>) {
        more.forEach { hashes[it.offset] = it }
    }

    /** the checked plaintext of [limit] bytes at [offset]; a short part ends the file of [size] (null if unknown) */
    suspend fun part(offset: Long, limit: Int, size: Long?): ByteArray {
        var reuploads = 0
        while (true) {
            when (val answer = client.cdnConnections().invoke(redirect.dcId, GetCdnFile(redirect.fileToken, offset, limit))) {
                is CdnFile -> {
                    if (answer.bytes.size > limit) throw CdnCheckException("cdn part at $offset is longer than $limit bytes")
                    val plain = decrypt(answer.bytes, offset)
                    verify(offset, plain, limit, size)
                    return plain
                }
                is CdnFileReuploadNeeded -> {
                    if (++reuploads > MAX_REUPLOADS) throw CdnCheckException("cdn part at $offset still missing after a reupload")
                    add(client.invokeOn(masterDc, ReuploadCdnFile(redirect.fileToken, answer.requestToken), TelegramClient.Kind.Download))
                }
            }
        }
    }

    /** aes-256-ctr with the last 4 bytes of the iv replaced by `offset / 16` big-endian */
    private fun decrypt(bytes: ByteArray, offset: Long): ByteArray {
        val iv = redirect.encryptionIv.copyOf()
        if (iv.size != 16 || redirect.encryptionKey.size != 32) throw CdnCheckException("bad cdn key or iv size")
        val block = offset / 16
        for (i in 0 until 4) iv[12 + i] = (block ushr (8 * (3 - i))).toByte()
        return AesCtr(redirect.encryptionKey, iv).process(bytes)
    }

    /**
     * checks every byte of [bytes] (at [offset]) against a hash from the master dc, in constant
     * time; a short part must end the file, so a cdn cannot cut it at a hash boundary
     *
     * see https://core.telegram.org/cdn#verifying-files
     */
    private suspend fun verify(offset: Long, bytes: ByteArray, limit: Int, size: Long?) {
        val end = offset + bytes.size
        var position = offset
        while (position < end) {
            val hash = hashes[position] ?: run {
                add(hashesFrom(position))
                hashes[position]
            } ?: throw CdnCheckException("no hash for cdn bytes at $position")
            if (hash.limit <= 0) throw CdnCheckException("empty hash range at $position")
            val rangeEnd = minOf(position + hash.limit, end)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(bytes, (position - offset).toInt(), (rangeEnd - position).toInt())
            if (!constantTimeEquals(digest.digest(), hash.hash)) throw CdnCheckException("cdn bytes at $position do not match their hash")
            position = rangeEnd
        }
        if (bytes.size < limit) {
            val truncated = if (size != null) end != size else hashes.keys.any { it >= end } || hashesFrom(end).isNotEmpty()
            if (truncated) throw CdnCheckException("cdn part at $offset ends before the file")
        }
    }

    private suspend fun hashesFrom(position: Long): List<FileHash> =
        client.invokeOn(masterDc, GetCdnFileHashes(redirect.fileToken, position), TelegramClient.Kind.Download).filter { it.offset >= position }

    private companion object {
        const val MAX_REUPLOADS = 3
    }
}

/**
 * cdn dc connections of a client: their own keys (checked against `help.getCdnConfig`), no user
 * data, no updates. a session without a call for [ClientConfig.fileSessionIdleMillis] is closed
 * like a download session; its key stays in memory, so the next call only reconnects
 */
internal class CdnConnections(private val client: TelegramClient) : AutoCloseable {
    private val random = SecureRandomSource()
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // changed under lock, read without it by close
    private val sessions = ConcurrentHashMap<Int, CdnSession>()
    private val authKeys = ConcurrentHashMap<Int, CdnAuthKey>()
    private var reaper: Job? = null
    private var addresses: List<DcAddress> = emptyList()
    private var keys: Map<Int, List<RsaPublicKey>> = emptyMap()

    /** how long one call may take, its connect and key exchange included; tests shorten it */
    @Volatile
    internal var callTimeoutMillis: Long = CALL_TIMEOUT_MILLIS

    /**
     * calls [function] on cdn dc [dcId]; a key the cdn forgot (-404) is replaced once. a call that
     * takes longer than [callTimeoutMillis] throws [MtProtoException], a cdn failure like any other
     */
    suspend fun <R : Any> invoke(dcId: Int, function: TlFunction<R>): R {
        val timeout = callTimeoutMillis
        return withTimeoutOrNull(timeout) { invokeNow(dcId, function) }
            ?: throw MtProtoException("cdn dc $dcId did not answer within $timeout ms")
    }

    private suspend fun <R> invokeNow(dcId: Int, function: TlFunction<R>): R {
        var resets = 0
        while (true) {
            val session = session(dcId)
            try {
                return session.call(function)
            } catch (e: TransportErrorException) {
                if (e.code != 404 || ++resets > 1) throw e
                drop(dcId, session, forgetKey = true)
            } catch (e: SessionClosedException) {
                if (++resets > 1) throw e
                drop(dcId, session, forgetKey = false)
            } finally {
                session.release()
            }
        }
    }

    private suspend fun drop(dcId: Int, session: CdnSession, forgetKey: Boolean) {
        val removed = lock.withLock {
            if (forgetKey) authKeys.remove(dcId, session.key)
            sessions.remove(dcId, session)
        }
        if (removed) session.session.close()
    }

    // the returned session counts the call; CdnSession.release ends it
    private suspend fun session(dcId: Int): CdnSession = lock.withLock {
        sessions[dcId]?.let {
            it.calls.incrementAndGet()
            return@withLock it
        }
        val config = client.config
        val addresses = cdnAddresses(dcId)
        val dialer = Dialer({ client.viaProxy(addresses) }, { client.connectTo(it) }, log = { config.logger?.log(it) })
        val key = authKeys[dcId] ?: newAuthKey(dcId, dialer).also { authKeys[dcId] = it }
        val session = MtProtoSession(key.authKey, key.serverSalt, key.messageIds, random, dialer::dial, config.session, config.logger, connectionInit = connectionInit)
        session.start()
        val idle = config.fileSessionIdleMillis
        if (reaper == null && idle > 0) reaper = scope.launch { closeIdle(idle) }
        CdnSession(session, key).also {
            it.calls.incrementAndGet()
            sessions[dcId] = it
        }
    }

    // keys of cdn dcs live in memory only: a cdn may drop them at any time
    private suspend fun newAuthKey(dcId: Int, dialer: Dialer): CdnAuthKey {
        val messageIds = MessageIdGenerator()
        val transport = dialer.dial()
        client.config.logger?.log("creating auth key for cdn dc $dcId")
        val result = try {
            AuthKeyExchange(transport, cdnKeys(dcId), dialer.address.handshakeDcId, random, messageIds).run()
        } finally {
            transport.close()
        }
        return CdnAuthKey(result.authKey, result.serverSalt, messageIds)
    }

    /** closes the sessions without a call for [idle] milliseconds, like the client's file sessions */
    private suspend fun closeIdle(idle: Long) {
        while (true) {
            delay(maxOf(idle / 4, MIN_IDLE_CHECK_MILLIS))
            val now = System.currentTimeMillis()
            val closed = lock.withLock {
                val idleDcs = sessions.filterValues { it.calls.get() == 0 && now - it.idleSince >= idle }.keys
                idleDcs.associateWith { sessions.remove(it) }
            }
            closed.forEach { (dcId, session) ->
                client.config.logger?.log("closing the idle session of cdn dc $dcId")
                session?.session?.close()
            }
        }
    }

    private suspend fun cdnAddresses(dcId: Int): List<DcAddress> {
        if (addresses.none { it.id == dcId }) {
            val options = client.invoke(GetConfig).dcOptions
            addresses = dcAddresses(options, client.config.testMode, cdn = true)
        }
        return candidates(addresses, dcId, media = false).ifEmpty { throw MtProtoException("no address known for cdn dc $dcId") }
    }

    private suspend fun cdnKeys(dcId: Int): List<RsaPublicKey> {
        if (keys[dcId].isNullOrEmpty()) {
            keys = client.invoke(GetCdnConfig).publicKeys.groupBy({ it.dcId }, { RsaPublicKey.fromPem(it.publicKey) })
        }
        return keys[dcId].orEmpty().ifEmpty { throw MtProtoException("no public key for cdn dc $dcId") }
    }

    /** replaces the open sessions' connections now, through the client's proxy of the moment */
    fun reconnectNow() {
        sessions.values.forEach { it.session.reconnectNow() }
    }

    override fun close() {
        scope.cancel()
        val open = sessions.values.toList()
        sessions.clear()
        authKeys.clear()
        open.forEach { it.session.close() }
    }

    /** a cdn dc's auth key with its first salt and the message ids sent with it */
    private class CdnAuthKey(val authKey: AuthKey, val serverSalt: Long, val messageIds: MessageIdGenerator)

    /**
     * a cdn session on [key], with the calls in flight and when the last one ended; the session
     * puts `initConnection` without the device details of the app on its first call
     */
    private class CdnSession(val session: MtProtoSession, val key: CdnAuthKey) {
        val calls = AtomicInteger()

        @Volatile
        var idleSince: Long = System.currentTimeMillis()

        suspend fun <R> call(function: TlFunction<R>): R = session.invoke(function)

        fun release() {
            idleSince = System.currentTimeMillis()
            calls.decrementAndGet()
        }
    }

    private val connectionInit = object : ConnectionInit {
        override fun <R> wrap(function: TlFunction<R>): TlFunction<R> = InvokeWithLayer(
            layer = LAYER,
            query = InitConnection(
                apiId = client.config.apiId,
                deviceModel = CDN_PLACEHOLDER,
                systemVersion = CDN_PLACEHOLDER,
                appVersion = client.config.appVersion,
                systemLangCode = "en",
                langPack = "",
                langCode = "en",
                query = function,
            ),
        )
    }

    private companion object {
        const val CDN_PLACEHOLDER = "unknown"
        const val MIN_IDLE_CHECK_MILLIS = 100L

        // a 128 kb part behind three others on a slow link, or a connect and key exchange; a cdn that takes longer is left for the master dc
        const val CALL_TIMEOUT_MILLIS = 30_000L
    }
}

private object CdnKey

/** the cdn connections of this client, created on first use and closed with it */
internal fun TelegramClient.cdnConnections(): CdnConnections =
    extensions.computeIfAbsent(CdnKey) { CdnConnections(this) } as CdnConnections
