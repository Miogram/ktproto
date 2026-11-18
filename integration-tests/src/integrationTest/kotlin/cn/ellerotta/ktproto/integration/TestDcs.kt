package cn.ellerotta.ktproto.integration

import cn.ellerotta.ktproto.session.ProtocolLogger
import org.junit.jupiter.api.Assumptions.assumeTrue

/** credentials of the integration tests, from env or local.properties via the test task's environment, never the command line */
internal object Credentials {
    val apiId: Int? = System.getenv("TELEGRAM_API_ID")?.toIntOrNull()
    val apiHash: String? = System.getenv("TELEGRAM_API_HASH")?.takeIf { it.isNotBlank() }

    fun require(): Pair<Int, String> {
        assumeTrue(apiId != null && apiHash != null, "set TELEGRAM_API_ID and TELEGRAM_API_HASH or telegram.apiId/apiHash in local.properties")
        return apiId!! to apiHash!!
    }
}

internal val printLogger = ProtocolLogger { println("  | $it") }
