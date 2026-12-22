package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.DhChecks
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.rsaUnpad
import cn.ellerotta.ktproto.crypto.sha1
import cn.ellerotta.ktproto.crypto.toFixedBytes
import cn.ellerotta.ktproto.crypto.toUnsignedBytes
import cn.ellerotta.ktproto.crypto.unsignedBigInteger
import cn.ellerotta.ktproto.mtproto.functions.ReqDHParams
import cn.ellerotta.ktproto.mtproto.functions.ReqPqMulti
import cn.ellerotta.ktproto.mtproto.functions.SetClientDHParams
import cn.ellerotta.ktproto.mtproto.types.ClientDHInnerData
import cn.ellerotta.ktproto.mtproto.types.DhGenOk
import cn.ellerotta.ktproto.mtproto.types.DhGenRetry
import cn.ellerotta.ktproto.mtproto.types.PQInnerDataDc
import cn.ellerotta.ktproto.mtproto.types.PQInnerDataTempDc
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.mtproto.types.ServerDHInnerData
import cn.ellerotta.ktproto.mtproto.types.ServerDHParamsOk
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.PlainMessage
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportPacket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** RSA key pair of the fake server */
public class FakeServerKey private constructor(
    public val publicKey: RsaPublicKey,
    internal val modulus: BigInteger,
    internal val privateExponent: BigInteger,
) {
    /** the public key as a pkcs#1 `-----BEGIN RSA PUBLIC KEY-----` block, as `help.getCdnConfig` sends it */
    public fun pem(): String {
        val der = der(0x30, der(0x02, publicKey.modulus.toByteArray()) + der(0x02, publicKey.exponent.toByteArray()))
        val base64 = java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN RSA PUBLIC KEY-----\n$base64\n-----END RSA PUBLIC KEY-----"
    }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val length = when {
            content.size < 0x80 -> byteArrayOf(content.size.toByte())
            content.size < 0x100 -> byteArrayOf(0x81.toByte(), content.size.toByte())
            else -> byteArrayOf(0x82.toByte(), (content.size shr 8).toByte(), content.size.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + content
    }

    public companion object {
        /** a key generated once per test JVM */
        public val shared: FakeServerKey by lazy { generate() }

        /** generates a new 2048-bit key pair */
        public fun generate(): FakeServerKey {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            val pair = generator.generateKeyPair()
            val pub = pair.public as RSAPublicKey
            val priv = pair.private as RSAPrivateKey
            return FakeServerKey(RsaPublicKey(pub.modulus, pub.publicExponent), priv.modulus, priv.privateExponent)
        }
    }
}

/**
 * an in-process MTProto server on a loopback TCP port, used to run the full client flow offline
 * see https://core.telegram.org/mtproto/auth_key
 */
public class FakeTelegramServer(
    public val dcId: Int = 2,
    public val test: Boolean = true,
    private val key: FakeServerKey = FakeServerKey.shared,
    public val rpc: FakeRpcHandler = FakeRpcHandler(),
) : AutoCloseable {
    private val random = SecureRandomSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    @Volatile
    private var mediaListener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    // media addresses that now belong to another cluster: file calls on them get MTPROTO_CLUSTER_INVALID
    private val retiredMediaListeners = CopyOnWriteArrayList<ServerSocket>()

    /** auth keys created by this server, by key id */
    public val authKeys: MutableMap<Long, AuthKey> = ConcurrentHashMap()

    /** human readable log of what the server received and did, for assertions and debugging */
    public val events: MutableList<String> = CopyOnWriteArrayList()

    /** answer the first `set_client_DH_params` with `dh_gen_retry` */
    @Volatile
    public var retryDhOnce: Boolean = false

    /**
     * the next n `req_pq_multi` get transport error -429 and a closed connection, as telegram
     * answers too many connections in a short time (https://core.telegram.org/mtproto/mtproto-transports#transport-errors)
     */
    public val floodHandshakes: AtomicInteger = AtomicInteger()

    /** fingerprints of unknown keys added to every `resPQ`, to send an oversized unauthenticated answer */
    @Volatile
    public var extraFingerprints: Int = 0

    /** the server public key, to be passed to the client as its server key */
    public val publicKey: RsaPublicKey get() = key.publicKey

    /** TCP port of the server */
    public val port: Int get() = listener.localPort

    /** address for the client configuration */
    public val address: DcAddress get() = DcAddress(dcId, "127.0.0.1", port, test = test)

    /** tcp port of the `media_only` address of this dc: same keys and sessions, its own listener */
    public val mediaPort: Int get() = mediaListener.localPort

    /** the regular address as a `dcOption` */
    public val option: DcOption get() = DcOption(id = dcId, ipAddress = "127.0.0.1", port = port)

    /** the media-only address as a `dcOption` */
    public val mediaOption: DcOption get() = DcOption(mediaOnly = true, id = dcId, ipAddress = "127.0.0.1", port = mediaPort)

    /** what `help.getConfig` announces for this dc; by default the regular address only */
    @Volatile
    public var dcOptions: List<DcOption> = listOf(option)

    /** lifetime of the `config` of `help.getConfig` (`expires` - `date`) */
    @Volatile
    public var configSeconds: Int = 3600

    /**
     * seconds the server's clock is ahead of the device's: its msg_ids, the `server_time` of a key exchange, the check of a
     * client's msg_id, salts, temporary keys and `date` and `expires` of `help.getConfig`
     */
    @Volatile
    public var clockOffsetSeconds: Int = 0

    /** the server's clock in ms ([clockOffsetSeconds] ahead of the device's) */
    internal fun nowMillis(): Long = System.currentTimeMillis() + clockOffsetSeconds * 1000L

    /** `autologin_token` of `help.getConfig` */
    @Volatile
    public var autologinToken: String? = null

    /** `webfile_dc_id` of `help.getConfig`, the dc `upload.getWebFile` goes to */
    @Volatile
    public var webfileDcId: Int = 4

    /**
     * moves the media address of this dc to a new port and announces it; the old one stays
     * reachable but belongs to another cluster, so file calls over it, also on connections opened
     * before, get `MTPROTO_CLUSTER_INVALID` like telegram after a media address changed
     */
    @Synchronized
    public fun moveMediaAddress() {
        val old = mediaListener
        retiredMediaListeners += old
        mediaListener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        accept(mediaListener, media = true)
        dcOptions = dcOptions.map { if (it.mediaOnly && it.port == old.localPort) mediaOption else it }
    }

    internal fun isRetiredMediaPort(port: Int): Boolean = retiredMediaListeners.any { it.localPort == port }

    private val connections = CopyOnWriteArrayList<ServerConnection>()

    // every client socket from its accept until its handler ends, those still in the transport's first bytes included
    private val sockets = ConcurrentHashMap.newKeySet<java.net.Socket>()

    /** client connections open now */
    public fun openConnections(): Int = connections.size

    private val accepted = java.util.concurrent.atomic.AtomicInteger()

    /** client connections accepted so far, closed ones included, so a test sees a connection that opened and closed again */
    public fun connectionsAccepted(): Int = accepted.get()

    /** when each client connection was accepted (`System.nanoTime` in ms), media ones included, in order */
    public val acceptTimes: MutableList<Long> = CopyOnWriteArrayList()

    /** client connections open now over a media address */
    public fun openMediaConnections(): Int = connections.count { it.media }

    /** switches for rare session behaviour */
    public val behaviour: SessionBehaviour = SessionBehaviour()

    /** other fake dcs announced in `help.getConfig` */
    public val otherDcs: MutableList<FakeTelegramServer> = CopyOnWriteArrayList()

    /** when set, `initConnection` with another api id fails with `API_ID_INVALID` */
    @Volatile
    public var expectedApiId: Int? = null

    /** how often each api method was executed, by constructor number */
    public val executions: MutableMap<Int, Int> = ConcurrentHashMap()

    /** message ids the client acknowledged */
    public val receivedAcks: MutableList<Long> = CopyOnWriteArrayList()

    /** size in bytes of the largest decrypted client message body (a container counts whole) */
    public val largestMessageBytes: AtomicInteger = AtomicInteger()

    /** quick acks sent back to clients ([SessionBehaviour.quickAcks]) */
    public val quickAcksSent: AtomicInteger = AtomicInteger()

    internal val answerCache = AnswerCache(MAX_CACHED_ANSWER_BYTES)
    internal val salts = ConcurrentHashMap<Long, Long>()
    private val sessions = ConcurrentHashMap<Long, FakeSessionState>()

    internal fun sessionState(sessionId: Long): FakeSessionState = sessions.getOrPut(sessionId) { FakeSessionState() }

    // per session the connection its last message came on: the one telegram answers it over
    private val sessionConnections = ConcurrentHashMap<Long, ServerConnection>()

    internal fun sessionUses(sessionId: Long, connection: ServerConnection) {
        sessionConnections[sessionId] = connection
    }

    /** the open connection [sessionId] uses now, null when it has none */
    internal fun connectionOf(sessionId: Long): ServerConnection? = sessionConnections[sessionId]?.takeIf { !it.closed && it in connections }

    private var lastMessageId = 0L

    /** a server msg_id from the clock, above every one given out before on any connection: unique within each session */
    @Synchronized
    internal fun nextMessageId(response: Boolean): Long {
        val now = nowMillis()
        var id = ((now / 1000) shl 32) or (((now % 1000) shl 32) / 1000 and 0xFFFFFFFCL)
        if (id <= (lastMessageId and 3L.inv())) id = (lastMessageId and 3L.inv()) + 4
        id = id or if (response) 1L else 3L
        lastMessageId = id
        return id
    }

    /** the current salt of the auth key [authKeyId], starting with the one of the key exchange */
    internal fun saltOf(authKeyId: Long): Long = salts.getOrPut(authKeyId) { random.nextLong() }

    /** gives every auth key a new salt, as telegram does every 30 minutes; messages with the old one get `bad_server_salt` */
    public fun rotateSalts() {
        salts.keys.forEach { salts[it] = random.nextLong() }
    }

    internal val temporaryKeys = ConcurrentHashMap<Long, TemporaryKeyState>()

    /** the key [authKeyId] if the server knows it; an expired temporary key is forgotten */
    internal fun liveKey(authKeyId: Long): AuthKey? {
        val temporary = temporaryKeys[authKeyId]
        if (temporary != null && nowMillis() / 1000 >= temporary.expiresAt) {
            events += "temporary key expired"
            forget(authKeyId)
            return null
        }
        return authKeys[authKeyId]
    }

    private fun forget(authKeyId: Long) {
        temporaryKeys.remove(authKeyId)
        authKeys.remove(authKeyId)
        salts.remove(authKeyId)
    }

    /** temporary keys that are bound, mapped to their permanent key ids */
    public fun boundKeys(): Map<Long, Long> = temporaryKeys.mapNotNull { (temporary, state) ->
        state.permanentKeyId?.takeIf { authKeys.containsKey(temporary) }?.let { temporary to it }
    }.toMap()

    /** forgets every temporary key like a server restart: they live in ram only (https://core.telegram.org/api/pfs) */
    public fun forgetTemporaryKeys() {
        temporaryKeys.keys.toList().forEach { forget(it) }
    }

    // the connection that last carried an api call, by the permanent key it acts for
    private val updatesConnections = ConcurrentHashMap<Long, ServerConnection>()

    /**
     * the call on [connection] makes it the one updates for [permanentKeyId] go to, as telegram
     * does: "update events are sent to an authorized user into the last active connection"
     * (https://core.telegram.org/api/updates#subscribing-to-updates)
     */
    internal fun subscribe(permanentKeyId: Long, connection: ServerConnection) {
        if (updatesConnections.put(permanentKeyId, connection) !== connection) events += "updates connection for $permanentKeyId"
    }

    // per permanent key the non-media connection of its last api call other than a file transfer, and the keys telegram ended
    private val mainConnections = ConcurrentHashMap<Long, ServerConnection>()
    private val duplicatedKeys: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * true when the authorization of [permanentKeyId] ended or ends now: with [SessionBehaviour.rejectParallelMainSessions] a
     * call on [connection] while another non-media connection that carried its calls is still open. a connection the client
     * closed just before gets a moment to end here
     */
    internal suspend fun parallelMain(permanentKeyId: Long, connection: ServerConnection): Boolean {
        if (permanentKeyId in duplicatedKeys) return true
        if (!behaviour.rejectParallelMainSessions || connection.media) return false
        val previous = mainConnections.put(permanentKeyId, connection)
        if (previous == null || previous === connection) return false
        withTimeoutOrNull(PARALLEL_GRACE_MILLIS) { while (previous in connections) delay(10) }
        if (previous !in connections) return false
        events += "parallel main sessions of $permanentKeyId"
        duplicatedKeys += permanentKeyId
        return true
    }

    /** open connections that receive updates: per auth key the last one that carried an api call */
    public fun updatesConnections(): Int = updatesConnections.values.toSet().count { it in connections }

    /**
     * pushes [update] like telegram: per auth key only to the connection that last carried an api
     * call other than file transfers or `invokeWithoutUpdates`; pings do not count. if that
     * connection is closed the update is lost, a client catches up with `updates.getDifference`
     */
    public suspend fun push(update: TlObject) {
        updatesConnections.values.toSet().filter { it in connections }.forEach { deliver(it, update) }
    }

    /**
     * pushes [update] like [push] but only for the permanent keys [authKeyIds], as telegram does
     * with what concerns one account or one device; returns the number of connections it went to
     */
    public suspend fun pushTo(authKeyIds: Set<Long>, update: TlObject): Int {
        val targets = updatesConnections.filterKeys { it in authKeyIds }.values.toSet().filter { it in connections }
        targets.forEach { deliver(it, update) }
        return targets.size
    }

    private suspend fun deliver(connection: ServerConnection, update: TlObject) {
        // a connection closing right now loses the update, as on telegram
        try {
            connection.push(update)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            events += "push lost: ${e.message}"
        }
    }

    /** sends [message] as a service message that is not content-related, such as `msgs_state_req`, to every encrypted session */
    public suspend fun pushService(message: TlObject) {
        connections.forEach { it.pushService(message) }
    }

    /**
     * sends the serialized [body] to every encrypted session as it is, with [messageId] instead of a
     * fresh one when given: messages telegram would not send, for the checks of a client
     */
    public suspend fun pushRaw(body: ByteArray, messageId: Long? = null, contentRelated: Boolean = false) {
        connections.forEach { it.pushRaw(body, messageId, contentRelated) }
    }

    init {
        accept(listener, media = false)
        accept(mediaListener, media = true)
    }

    private fun accept(socketListener: ServerSocket, media: Boolean) {
        scope.launch {
            while (isActive) {
                val socket = try {
                    socketListener.accept()
                } catch (_: SocketException) {
                    break
                }
                sockets += socket
                acceptTimes += System.nanoTime() / 1_000_000
                if (media) events += "media connection"
                launch { handle(socket, media) }
            }
        }
    }

    /**
     * while true the dc's addresses (the media one too) refuse every connection, as a network that is gone: its listeners
     * are closed, so a client's connect fails instead of reaching a socket that closes again, and they listen again on the
     * same ports once it is false. the connections already open stay until [dropConnections]
     */
    @Volatile
    public var refusing: Boolean = false
        @Synchronized set(value) {
            if (value == field) return
            field = value
            if (value) {
                listener.close()
                mediaListener.close()
            } else {
                listener = listen(listener.localPort)
                mediaListener = listen(mediaListener.localPort)
                accept(listener, media = false)
                accept(mediaListener, media = true)
            }
        }

    private fun listen(port: Int) = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 50)
    }

    /** closes every open client connection, also one whose first bytes did not come yet (the server keeps listening) */
    public fun dropConnections() {
        connections.forEach {
            it.closed = true
            it.transport.close()
        }
        sockets.forEach { it.close() }
    }

    override fun close() {
        listener.close()
        mediaListener.close()
        retiredMediaListeners.forEach { it.close() }
        dropConnections()
        scope.cancel()
    }

    private suspend fun handle(socket: java.net.Socket, media: Boolean) {
        try {
            serve(socket, media)
        } finally {
            sockets -= socket
        }
    }

    private suspend fun serve(socket: java.net.Socket, media: Boolean) {
        val transport = try {
            MtProtoTransport.accept(TcpConnection.wrap(socket), random)
        } catch (e: Exception) {
            events += "accept failed: ${e.message}"
            socket.close()
            return
        }
        val connection = ServerConnection(this, transport, random, media, socket.localPort)
        connections += connection
        accepted.incrementAndGet()
        try {
            while (true) {
                val packet = transport.receive()
                if (packet !is TransportPacket.Payload) continue
                val bytes = packet.bytes
                if (bytes.size >= 8 && TlReader(bytes).readLong() == 0L) {
                    handshake.handle(connection, PlainMessage.decode(bytes))
                } else {
                    connection.onEncrypted(bytes, packet.quickAck)
                }
            }
        } catch (e: Exception) {
            events += "connection closed: ${e::class.simpleName}: ${e.message}"
        } finally {
            connection.closed = true
            connections -= connection
            transport.close()
        }
    }

    private val handshake = HandshakeHandler()

    /** server side of the auth key exchange */
    private inner class HandshakeHandler {
        suspend fun handle(connection: ServerConnection, message: PlainMessage) {
            val reader = TlReader(message.body)
            val state = connection.handshake
            when (reader.peekInt()) {
                ReqPqMulti.CONSTRUCTOR_ID -> {
                    val request = ReqPqMulti.decode(reader)
                    events += "req_pq_multi"
                    if (floodHandshakes.getAndUpdate { maxOf(it - 1, 0) } > 0) {
                        events += "transport flood"
                        connection.sendTransportError(-429)
                        connection.transport.close()
                        return
                    }
                    val p = BigInteger.probablePrime(31, java.security.SecureRandom())
                    var q = BigInteger.probablePrime(31, java.security.SecureRandom())
                    while (q == p) q = BigInteger.probablePrime(31, java.security.SecureRandom())
                    state.nonce = request.nonce
                    state.serverNonce = random.bytes(16)
                    state.pq = p.multiply(q)
                    connection.sendPlain(ResPQ(request.nonce, state.serverNonce, state.pq.toUnsignedBytes(), listOf(publicKey.fingerprint) + List(extraFingerprints) { it + 1L }))
                }
                ReqDHParams.CONSTRUCTOR_ID -> {
                    val request = ReqDHParams.decode(reader)
                    events += "req_DH_params"
                    require(constantTimeEquals(request.nonce, state.nonce)) { "nonce" }
                    require(constantTimeEquals(request.serverNonce, state.serverNonce)) { "server_nonce" }
                    require(request.publicKeyFingerprint == publicKey.fingerprint) { "fingerprint" }
                    require(unsignedBigInteger(request.p).multiply(unsignedBigInteger(request.q)) == state.pq) { "p*q" }
                    val data = rsaUnpad(request.encryptedData, key.modulus, key.privateExponent)
                    val innerReader = TlReader(data)
                    val (newNonce, dc) = when (innerReader.peekInt()) {
                        PQInnerDataDc.CONSTRUCTOR_ID -> PQInnerDataDc.decode(innerReader).let {
                            state.expiresIn = null
                            it.newNonce to it.dc
                        }
                        PQInnerDataTempDc.CONSTRUCTOR_ID -> PQInnerDataTempDc.decode(innerReader).let {
                            state.expiresIn = it.expiresIn
                            it.newNonce to it.dc
                        }
                        else -> error("unexpected inner data")
                    }
                    val expected = if (connection.media) -address.handshakeDcId else address.handshakeDcId
                    if (dc != expected) {
                        events += "wrong dc $dc"
                        connection.sendTransportError(-444)
                        return
                    }
                    state.newNonce = newNonce
                    state.a = unsignedBigInteger(random.bytes(256))
                    val g = BigInteger.valueOf(3)
                    val gA = g.modPow(state.a, DhChecks.KNOWN_SAFE_PRIME)
                    val answer = ServerDHInnerData(
                        nonce = state.nonce,
                        serverNonce = state.serverNonce,
                        g = 3,
                        dhPrime = DhChecks.KNOWN_SAFE_PRIME.toUnsignedBytes(),
                        gA = gA.toUnsignedBytes(),
                        serverTime = (nowMillis() / 1000).toInt(),
                    ).toByteArray()
                    val withHash = sha1(answer) + answer
                    val padded = withHash + random.bytes((16 - withHash.size % 16) % 16)
                    val (tmpKey, tmpIv) = MtProtoKdf.handshakeKeyIv(newNonce, state.serverNonce)
                    connection.sendPlain(ServerDHParamsOk(state.nonce, state.serverNonce, AesIge.encrypt(padded, tmpKey, tmpIv)))
                }
                SetClientDHParams.CONSTRUCTOR_ID -> {
                    val request = SetClientDHParams.decode(reader)
                    events += "set_client_DH_params"
                    val (tmpKey, tmpIv) = MtProtoKdf.handshakeKeyIv(state.newNonce, state.serverNonce)
                    val decrypted = AesIge.decrypt(request.encryptedData, tmpKey, tmpIv)
                    val innerReader = TlReader(decrypted, 20)
                    val inner = ClientDHInnerData.decode(innerReader)
                    require(constantTimeEquals(sha1(decrypted.copyOfRange(20, innerReader.position)), decrypted.copyOfRange(0, 20))) {
                        "client data hash"
                    }
                    val gB = unsignedBigInteger(inner.gB)
                    DhChecks.checkPublicValue(gB, DhChecks.KNOWN_SAFE_PRIME, "g_b")
                    val authKey = AuthKey(gB.modPow(state.a, DhChecks.KNOWN_SAFE_PRIME).toFixedBytes(256))
                    if (retryDhOnce && !state.retried) {
                        state.retried = true
                        events += "dh_gen_retry"
                        connection.sendPlain(DhGenRetry(state.nonce, state.serverNonce, MtProtoKdf.newNonceHash(state.newNonce, 2, authKey)))
                        return
                    }
                    if (state.retried) require(inner.retryId != 0L) { "retry_id must be set after dh_gen_retry" }
                    authKeys[authKey.id] = authKey
                    salts[authKey.id] = MtProtoKdf.initialServerSalt(state.newNonce, state.serverNonce)
                    val expiresIn = state.expiresIn
                    if (expiresIn != null) {
                        temporaryKeys[authKey.id] = TemporaryKeyState(nowMillis() / 1000 + expiresIn)
                        events += "temporary key ${authKey.id} for $expiresIn s"
                    } else {
                        events += "dh_gen_ok ${authKey.id}"
                    }
                    connection.sendPlain(DhGenOk(state.nonce, state.serverNonce, MtProtoKdf.newNonceHash(state.newNonce, 1, authKey)))
                }
                else -> {
                    events += "unexpected plain message"
                    connection.sendTransportError(-404)
                }
            }
        }
    }
}

/** per-connection handshake state of the fake server */
internal class HandshakeState {
    var nonce = ByteArray(16)
    var serverNonce = ByteArray(16)
    var newNonce = ByteArray(32)
    var pq: BigInteger = BigInteger.ZERO
    var a: BigInteger = BigInteger.ZERO
    var retried = false
    var expiresIn: Int? = null
}

// how long a connection the client closed may stay open here before a call on another one counts as parallel
private const val PARALLEL_GRACE_MILLIS = 1_000L

// the answers a server keeps for calls sent again under their msg_id, oldest dropped first past this many bytes: a 50 mb
// download kept every part for the life of the server
private const val MAX_CACHED_ANSWER_BYTES = 16L * 1024 * 1024

/** answers by session and msg_id, at most [maxBytes] of them, the oldest dropped first */
internal class AnswerCache(private val maxBytes: Long) {
    private val answers = LinkedHashMap<String, ByteArray>()
    private var bytes = 0L

    @Synchronized
    operator fun get(key: String): ByteArray? = answers[key]

    @Synchronized
    fun containsKey(key: String): Boolean = answers.containsKey(key)

    @Synchronized
    operator fun set(key: String, answer: ByteArray) {
        answers.put(key, answer)?.let { bytes -= it.size }
        bytes += answer.size
        val oldest = answers.entries.iterator()
        while (bytes > maxBytes && answers.size > 1) {
            bytes -= oldest.next().value.size
            oldest.remove()
        }
    }
}
