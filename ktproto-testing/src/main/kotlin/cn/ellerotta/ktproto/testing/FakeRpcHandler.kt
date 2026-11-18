package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.types.Config
import cn.ellerotta.ktproto.api.types.NearestDc
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import java.util.concurrent.ConcurrentHashMap

/** answer of a fake rpc handler */
public sealed interface FakeAnswer {
    /** a successful result */
    public class Result(public val value: TlObject) : FakeAnswer

    /** an already serialized result, for results that are not tl objects (vectors, bools) */
    public class Raw(public val bytes: ByteArray) : FakeAnswer

    /** an `rpc_error` */
    public data class Error(val code: Int, val message: String) : FakeAnswer
}

/** context of one call handled by the fake server */
public class FakeCall internal constructor(
    public val server: FakeTelegramServer,
    public val layer: Int?,
    public val apiId: Int?,
) {
    /** the auth key id of the calling connection */
    public var authKeyId: Long = 0L
        internal set

    /** the msg_id of the request, for answers that name it */
    public var messageId: Long = 0L
        internal set

    /** the session_id of the calling session */
    public var sessionId: Long = 0L
        internal set
}

/** api methods of the fake server, keyed by constructor number */
public class FakeRpcHandler {
    /** handles one request; the reader is positioned on the constructor number */
    public fun interface Handler {
        public suspend fun FakeCall.handle(request: TlReader): FakeAnswer
    }

    private val handlers = ConcurrentHashMap<Int, Handler>()

    init {
        on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Result(NearestDc(country = "NL", thisDc = server.dcId, nearestDc = server.dcId)) }
        on(GetConfig.CONSTRUCTOR_ID) { FakeAnswer.Result(fakeConfig(server)) }
    }

    /** registers [handler] for the method with [constructorId] */
    public fun on(constructorId: Int, handler: Handler) {
        handlers[constructorId] = handler
    }

    /** the handler registered for [constructorId], null without one: a test's own handler can wrap the one it replaces */
    public fun handler(constructorId: Int): Handler? = handlers[constructorId]

    internal suspend fun dispatch(call: FakeCall, request: TlReader): FakeAnswer {
        val handler = handlers[request.peekInt()] ?: return FakeAnswer.Error(400, "METHOD_NOT_IMPLEMENTED_IN_FAKE_SERVER")
        return with(handler) { call.handle(request) }
    }

    public companion object {
        /** a `config` that points at [server] and the other fake dcs registered with it */
        public fun fakeConfig(server: FakeTelegramServer): Config = Config(
            date = (System.currentTimeMillis() / 1000).toInt() + server.clockOffsetSeconds,
            expires = (System.currentTimeMillis() / 1000).toInt() + server.clockOffsetSeconds + server.configSeconds,
            testMode = server.test,
            thisDc = server.dcId,
            dcOptions = (listOf(server) + server.otherDcs).flatMap { it.dcOptions },
            dcTxtDomainName = "fake",
            chatSizeMax = 200,
            megagroupSizeMax = 200000,
            forwardedCountMax = 100,
            onlineUpdatePeriodMs = 210000,
            offlineBlurTimeoutMs = 5000,
            offlineIdleTimeoutMs = 30000,
            onlineCloudTimeoutMs = 300000,
            notifyCloudDelayMs = 30000,
            notifyDefaultDelayMs = 1500,
            pushChatPeriodMs = 60000,
            pushChatLimit = 2,
            editTimeLimit = 172800,
            revokeTimeLimit = 2147483647,
            revokePmTimeLimit = 2147483647,
            ratingEDecay = 2419200,
            stickersRecentLimit = 200,
            channelsReadMediaPeriod = 604800,
            callReceiveTimeoutMs = 20000,
            callRingTimeoutMs = 90000,
            callConnectTimeoutMs = 30000,
            callPacketTimeoutMs = 10000,
            meUrlPrefix = "https://t.me/",
            captionLengthMax = 1024,
            messageLengthMax = 4096,
            webfileDcId = server.webfileDcId,
            autologinToken = server.autologinToken,
        )
    }
}
