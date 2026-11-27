package cn.ellerotta.ktproto.session

/** base class of all protocol level errors raised by ktproto */
public open class MtProtoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** the auth key exchange failed (bad answer, failed check, `dh_gen_fail`, timeout) */
public class AuthKeyExchangeException(message: String, cause: Throwable? = null) : MtProtoException(message, cause)

/**
 * the server sent a transport error: a negative 32-bit code instead of a payload
 * see https://core.telegram.org/mtproto/mtproto-transports#transport-errors
 */
public class TransportErrorException(public val code: Int) : MtProtoException("transport error -$code")

/** the session was closed while a request was pending */
public class SessionClosedException(message: String = "session closed", cause: Throwable? = null) :
    MtProtoException(message, cause)

/** a serialized request of [size] bytes is over the [limit] of one message; it was not sent */
public class RequestTooLargeException(public val size: Int, public val limit: Int) :
    MtProtoException("request of $size bytes is over the limit of $limit bytes")

/**
 * the server rejected a message with `bad_msg_notification` and the session could not recover by itself
 * see https://core.telegram.org/mtproto/service_messages_about_messages
 */
public class BadMessageException(public val errorCode: Int) : MtProtoException("bad_msg_notification $errorCode")

/**
 * an `rpc_error` returned for an RPC call, see https://core.telegram.org/api/errors. [method] is the schema name of the
 * call it answered (`channels.getFullChannel`, the call inside `invokeWithLayer` and `initConnection`), null when unknown;
 * the message names it: `400 CHANNEL_PRIVATE (channels.getFullChannel)`
 */
public open class RpcException(
    public val code: Int,
    public val errorMessage: String,
    public val method: String? = null,
) : MtProtoException(if (method == null) "$code $errorMessage" else "$code $errorMessage ($method)") {
    /** the error message with a trailing numeric parameter removed (`FLOOD_WAIT_17` -> `FLOOD_WAIT`) */
    public val type: String get() = errorMessage.replace(TRAILING_NUMBER, "")

    /** the trailing numeric parameter of the message, if any (`FLOOD_WAIT_17` -> 17) */
    public val parameter: Int? get() = TRAILING_NUMBER.find(errorMessage)?.value?.drop(1)?.toIntOrNull()

    public companion object {
        private val TRAILING_NUMBER = Regex("_\\d+$")

        /** creates the most specific exception for an `rpc_error` answering [method] */
        public fun of(code: Int, message: String, method: String? = null): RpcException {
            val probe = RpcException(code, message, method)
            val parameter = probe.parameter
            return when {
                code == 303 && parameter != null && probe.type.endsWith("_MIGRATE") ->
                    MigrateException(code, message, probe.type.removeSuffix("_MIGRATE"), parameter, method)
                code == 420 && parameter != null && probe.type.contains("WAIT") ->
                    FloodWaitException(code, message, parameter, method)
                else -> probe
            }
        }
    }
}

/**
 * `303 SEE_OTHER`: the request must be repeated on another DC (`PHONE_MIGRATE_X`, `NETWORK_MIGRATE_X`,
 * `USER_MIGRATE_X`, `FILE_MIGRATE_X`, `STATS_MIGRATE_X`)
 */
public class MigrateException(
    code: Int,
    errorMessage: String,
    public val kind: String,
    public val dcId: Int,
    method: String? = null,
) : RpcException(code, errorMessage, method)

/** `420 FLOOD`: `FLOOD_WAIT_X`, `FLOOD_PREMIUM_WAIT_X`, `SLOWMODE_WAIT_X` */
public class FloodWaitException(
    code: Int,
    errorMessage: String,
    public val seconds: Int,
    method: String? = null,
) : RpcException(code, errorMessage, method)

/**
 * the server does not know the permanent auth key: `auth.bindTempAuthKey` answered
 * `ENCRYPTED_MESSAGE_INVALID` for a key older than 60 s, see https://core.telegram.org/api/pfs
 */
public class AuthKeyUnknownException(message: String) : MtProtoException(message)
