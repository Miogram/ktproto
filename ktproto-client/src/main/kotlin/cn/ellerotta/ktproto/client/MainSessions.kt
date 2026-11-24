package cn.ellerotta.ktproto.client

import java.util.concurrent.ConcurrentHashMap

/**
 * another client in this process has the main session of this login's key on dc [dcId] open: telegram ends a login whose
 * main session talks to its non-media dc over two connections at once (`406 AUTH_KEY_DUPLICATED`), so the call is refused
 * instead. one client per login: use the one open, or close it first
 */
public class MainSessionTakenException(public val dcId: Int) :
    IllegalStateException("another client in this process has the main session of this login on dc $dcId open; use that client or close it first")

/**
 * the main sessions open in this process by permanent key and dc. telegram ends a login whose main session talks to its
 * non-media dc over two connections at once (`406 AUTH_KEY_DUPLICATED`, https://core.telegram.org/api/errors#406-not-acceptable),
 * also when two clients of one login run in one process: a second client's main session is refused while the first's is open
 */
internal object MainSessions {
    /** a main session of the client [owner] */
    class Claim(val owner: Any)

    private val open = ConcurrentHashMap<Pair<Long, Int>, Claim>()

    /**
     * makes [claim] the main session of the key [keyId] on [dcId]; throws [MainSessionTakenException] while another client's
     * is open. the same client's next session replaces its own
     */
    fun claim(keyId: Long, dcId: Int, claim: Claim) {
        val held = open.merge(keyId to dcId, claim) { current, new -> if (current.owner === new.owner) new else current }
        if (held !== claim) throw MainSessionTakenException(dcId)
    }

    /** [claim] closes: it holds the key [keyId] on [dcId] no longer */
    fun release(keyId: Long, dcId: Int, claim: Claim) {
        open.remove(keyId to dcId, claim)
    }
}
