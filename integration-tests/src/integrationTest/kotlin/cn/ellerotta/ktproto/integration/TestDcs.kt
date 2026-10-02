package cn.ellerotta.ktproto.integration

import cn.ellerotta.ktproto.session.ProtocolLogger
import org.junit.jupiter.api.Assumptions.assumeTrue

/** credentials of the integration tests, from env or local.properties via system properties */
internal object Credentials {
    val apiId: Int? = System.getProperty("telegram.apiId")?.toIntOrNull()
    val apiHash: String? = System.getProperty("telegram.apiHash")?.takeIf { it.isNotBlank() }

    fun require(): Pair<Int, String> {
        assumeTrue(apiId != null && apiHash != null, "set TELEGRAM_API_ID and TELEGRAM_API_HASH or telegram.apiId/apiHash in local.properties")
        return apiId!! to apiHash!!
    }
}

internal val printLogger = ProtocolLogger { println("  | $it") }
