package cn.ellerotta.ktproto.session

/** Base class of all protocol level errors raised by ktproto. */
public open class MtProtoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The auth key exchange failed (bad answer, failed check, `dh_gen_fail`, timeout). */
public class AuthKeyExchangeException(message: String, cause: Throwable? = null) : MtProtoException(message, cause)

/**
 * The server sent a transport error: a negative 32-bit code instead of a payload, see
 * https://core.telegram.org/mtproto/mtproto-transports#transport-errors.
 *
 * @property code the absolute error code, for example 404 (auth key not found), 429 (transport
 *   flood) or 444 (invalid DC).
 */
public class TransportErrorException(public val code: Int) : MtProtoException("transport error -$code")

/** The session was closed while a request was pending. */
public class SessionClosedException(message: String = "session closed", cause: Throwable? = null) :
    MtProtoException(message, cause)

/**
 * The server rejected a message with `bad_msg_notification` and the session could not recover
 * by itself (see https://core.telegram.org/mtproto/service_messages_about_messages).
 */
public class BadMessageException(public val errorCode: Int) : MtProtoException("bad_msg_notification $errorCode")

/**
 * An `rpc_error` returned for an RPC call (https://core.telegram.org/api/errors).
 *
 * @property code error code, similar to an HTTP status (400, 401, 303, 420, 500, ...).
 * @property errorMessage the error type, for example `PHONE_NUMBER_INVALID`.
 */
public open class RpcException(
    public val code: Int,
    public val errorMessage: String,
) : MtProtoException("$code $errorMessage") {
    /** The error message with a trailing numeric parameter removed (`FLOOD_WAIT_17` -> `FLOOD_WAIT`). */
    public val type: String get() = errorMessage.replace(TRAILING_NUMBER, "")

    /** The trailing numeric parameter of the message, if any (`FLOOD_WAIT_17` -> 17). */
    public val parameter: Int? get() = TRAILING_NUMBER.find(errorMessage)?.value?.drop(1)?.toIntOrNull()

    public companion object {
        private val TRAILING_NUMBER = Regex("_\\d+$")

        /** Creates the most specific exception for an `rpc_error`. */
        public fun of(code: Int, message: String): RpcException {
            val probe = RpcException(code, message)
            val parameter = probe.parameter
            return when {
                code == 303 && parameter != null && probe.type.endsWith("_MIGRATE") ->
                    MigrateException(code, message, probe.type.removeSuffix("_MIGRATE"), parameter)
                code == 420 && parameter != null && probe.type.contains("WAIT") ->
                    FloodWaitException(code, message, parameter)
                else -> probe
            }
        }
    }
}

/**
 * `303 SEE_OTHER`: the request must be repeated on another DC (`PHONE_MIGRATE_X`,
 * `NETWORK_MIGRATE_X`, `USER_MIGRATE_X`, `FILE_MIGRATE_X`, `STATS_MIGRATE_X`).
 *
 * @property kind `PHONE`, `NETWORK`, `USER`, `FILE`, `STATS`.
 * @property dcId the DC to repeat the request on.
 */
public class MigrateException(
    code: Int,
    errorMessage: String,
    public val kind: String,
    public val dcId: Int,
) : RpcException(code, errorMessage)

/**
 * `420 FLOOD`: `FLOOD_WAIT_X`, `FLOOD_PREMIUM_WAIT_X`, `SLOWMODE_WAIT_X`.
 *
 * @property seconds how long to wait before repeating the request.
 */
public class FloodWaitException(
    code: Int,
    errorMessage: String,
    public val seconds: Int,
) : RpcException(code, errorMessage)
