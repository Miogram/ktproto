package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.account.GetPassword
import cn.ellerotta.ktproto.api.functions.auth.CheckPassword
import cn.ellerotta.ktproto.api.types.InputCheckPasswordSRP
import cn.ellerotta.ktproto.api.types.PasswordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow
import cn.ellerotta.ktproto.api.types.account.Password
import cn.ellerotta.ktproto.api.types.auth.TypeAuthorization
import cn.ellerotta.ktproto.crypto.PasswordSrp
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** the account has no 2fa password, or the server asks for a password algorithm this library does not know */
public class PasswordAlgorithmException(message: String) : MtProtoException(message)

/**
 * builds the srp proof of [password] for the `account.password` state [state], for
 * `auth.checkPassword` and other methods that take an `InputCheckPasswordSRP`; the key
 * derivation runs 100000 rounds of pbkdf2, so call it off the main thread
 * see https://core.telegram.org/api/srp
 */
public fun passwordCheck(state: Password, password: String): InputCheckPasswordSRP {
    if (!state.hasPassword) throw PasswordAlgorithmException("the account has no password")
    val algo = state.currentAlgo as? PasswordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow
        ?: throw PasswordAlgorithmException("unsupported password algorithm ${state.currentAlgo}")
    val srpB = state.srpB ?: throw PasswordAlgorithmException("srp_B is missing")
    val srpId = state.srpId ?: throw PasswordAlgorithmException("srp_id is missing")
    val answer = PasswordSrp.check(password.encodeToByteArray(), algo.salt1, algo.salt2, algo.g, algo.p, srpB, SecureRandomSource())
    return InputCheckPasswordSRP(srpId = srpId, A = answer.a, M1 = answer.m1)
}

/**
 * finishes a login after `auth.signIn` failed with `SESSION_PASSWORD_NEEDED`: fetches the srp
 * parameters with `account.getPassword` and sends the proof with `auth.checkPassword`. a wrong
 * password fails with `PASSWORD_HASH_INVALID`; an expired `srp_id` is retried once
 */
public suspend fun TelegramClient.checkPassword(password: String): TypeAuthorization {
    var attempt = 0
    while (true) {
        val state = invoke(GetPassword)
        val check = withContext(Dispatchers.Default) { passwordCheck(state, password) }
        try {
            return invoke(CheckPassword(check))
        } catch (e: RpcException) {
            if (e.errorMessage != "SRP_ID_INVALID" || ++attempt > 1) throw e
        }
    }
}
