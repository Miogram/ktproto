package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.unwrapGzipPacked
import cn.ellerotta.ktproto.traced
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * updates pushed by the home dc, decoded as `Updates`
 *
 * kept outside [TelegramClient] so the large `Updates` type graph is only part of an app that
 * calls this function; objects of other types are skipped. an update or message with a
 * constructor of a newer layer becomes `TypeUpdate.Undecodable` or `TypeMessage.Undecodable`
 * when the rest of the batch still decodes ([TlReader.readRecovering])
 */
public fun TelegramClient.updates(): Flow<TypeUpdates> = rawUpdates.mapNotNull(::decodeUpdates)

/** [bytes] pushed by the home dc as `Updates`, null for objects of other types */
internal fun TelegramClient.decodeUpdates(bytes: ByteArray): TypeUpdates? = try {
    traced("ktproto:updatesDecode") {
        TlReader(bytes).unwrapGzipPacked().readRecovering({ start, end, id ->
            config.logger?.log("updates: skipped ${end - start} bytes with the unknown constructor 0x${id.toUInt().toString(16)}")
        }) { TypeUpdates.decode(this) }
    }
} catch (e: TlDecodeException) {
    config.logger?.log("updates: cannot decode ${bytes.size} bytes: ${e.message}")
    null
}
