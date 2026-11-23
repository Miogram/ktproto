package cn.ellerotta.ktproto.client

import java.util.concurrent.ConcurrentHashMap

/**
 * the main sessions open in this process by permanent key and dc. telegram ends a login whose main session talks to its
 * non-media dc over two connections at once (`406 AUTH_KEY_DUPLICATED`, https://core.telegram.org/api/errors#406-not-acceptable),
 * also when two clients of one login run in one process: the client that opens one closes the other client's first
 */
internal object MainSessions {
    /** a main session of the client [owner]; [close] closes it and returns once its connection is closed */
    class Claim(val owner: Any, val close: suspend () -> Unit)

    private val open = ConcurrentHashMap<Pair<Long, Int>, Claim>()

    /** makes [claim] the main session of the key [keyId] on [dcId], after closing another client's */
    suspend fun claim(keyId: Long, dcId: Int, claim: Claim) {
        val previous = open.put(keyId to dcId, claim) ?: return
        // a session of the same client is closing already
        if (previous.owner !== claim.owner) previous.close()
    }

    /** [claim] closes: it holds the key [keyId] on [dcId] no longer */
    fun release(keyId: Long, dcId: Int, claim: Claim) {
        open.remove(keyId to dcId, claim)
    }
}
