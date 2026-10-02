package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.unwrapGzipPacked
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * updates pushed by the home dc, decoded as `Updates`
 *
 * kept outside [TelegramClient] so the large `Updates` type graph is only part of an app that
 * calls this function; objects of other types are skipped
 */
public fun TelegramClient.updates(): Flow<TypeUpdates> = rawUpdates.mapNotNull { bytes ->
    try {
        TypeUpdates.decode(TlReader(bytes).unwrapGzipPacked())
    } catch (_: TlDecodeException) {
        null
    }
}
