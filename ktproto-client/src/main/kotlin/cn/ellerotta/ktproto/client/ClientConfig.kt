package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.session.TelegramServers
import cn.ellerotta.ktproto.transport.TransportOptions

/**
 * configuration of a [TelegramClient]
 *
 * @property apiId api id from https://my.telegram.org
 * @property apiHash api hash from https://my.telegram.org
 * @property testMode use the test servers and the test rsa key
 * @property dcs addresses for the first connection; replaced by `help.getConfig` later
 * @property defaultDcId dc used when no session is stored
 * @property floodWaitThresholdSeconds flood waits (`FLOOD_WAIT_X`, `FLOOD_PREMIUM_WAIT_X`) a call
 *   waits out in total before the error goes to its caller, like tdlib's 60 s; after such an error
 *   every call of the same method waits until the wait is over (or fails at once when the rest is
 *   over this) instead of being sent. `SLOWMODE_WAIT_X` always goes to the caller
 * @property perfectForwardSecrecy encrypt with temporary keys bound to the stored permanent keys,
 *   see https://core.telegram.org/api/pfs. a transport error -404 is plaintext and unauthenticated
 *   (telegram has no authenticated rejection of a key): with pfs it only renews the temporary key,
 *   without pfs two in a row before any message decrypts reset the permanent key, and on the home
 *   dc the login, so anyone on the network path can force a new login
 * @property fileSessionIdleMillis download and upload sessions without a call for this long are
 *   closed and opened again on the next file call (0 or less: never); main sessions stay open
 * @property appVersion the version of the app, sent in `initConnection` (`app_version`) and
 *   shown in telegram's active sessions; `unknown` unless the app passes its own
 *   (`androidClientConfig` passes the package's `versionName`). the library's version is
 *   `KtprotoVersion.NAME`
 * @property receiveUpdates false for a helper client next to no other of its login (an account an app does not show):
 *   every call of its main sessions goes out in `invokeWithoutUpdates`, so telegram never sends it updates, and it never
 *   catches up on a new connection; an [UpdatesManager] refuses to start on it
 *   (https://core.telegram.org/api/updates#subscribing-to-updates)
 */
public data class ClientConfig(
    val apiId: Int,
    val apiHash: String,
    val testMode: Boolean = false,
    val dcs: List<DcAddress> = if (testMode) TelegramServers.testDcs() else TelegramServers.productionDcs(),
    val serverKeys: List<RsaPublicKey> = if (testMode) TelegramServers.testKeys() else TelegramServers.productionKeys(),
    val defaultDcId: Int = 2,
    val transport: TransportOptions = TransportOptions(),
    val storage: SessionStorage = InMemorySessionStorage(),
    val deviceModel: String = "ktproto",
    val systemVersion: String = System.getProperty("os.name") ?: "unknown",
    val appVersion: String = "unknown",
    val systemLangCode: String = "en",
    val langPack: String = "",
    val langCode: String = "en",
    val floodWaitThresholdSeconds: Int = 60,
    val session: SessionConfig = SessionConfig(),
    val logger: ProtocolLogger? = null,
    val perfectForwardSecrecy: Boolean = true,
    val fileSessionIdleMillis: Long = 60_000,
    val receiveUpdates: Boolean = true,
) {
    /** the generated form with the api hash hidden, so a config in a log or crash report does not carry it */
    override fun toString(): String =
        "ClientConfig(apiId=$apiId, apiHash=<hidden>, testMode=$testMode, dcs=$dcs, serverKeys=$serverKeys, " +
            "defaultDcId=$defaultDcId, transport=$transport, storage=$storage, deviceModel=$deviceModel, " +
            "systemVersion=$systemVersion, appVersion=$appVersion, systemLangCode=$systemLangCode, langPack=$langPack, " +
            "langCode=$langCode, floodWaitThresholdSeconds=$floodWaitThresholdSeconds, session=$session, logger=$logger, " +
            "perfectForwardSecrecy=$perfectForwardSecrecy, fileSessionIdleMillis=$fileSessionIdleMillis, receiveUpdates=$receiveUpdates)"
}
