package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.InputPeerPhotoFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import cn.ellerotta.ktproto.session.MigrateException
import cn.ellerotta.ktproto.session.MtProtoException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * one downloaded part of a file
 *
 * @property offset position of [bytes] in the file
 * @property total expected size if it was given to [downloadFile], otherwise null
 */
public class FilePart(public val offset: Long, public val bytes: ByteArray, public val total: Long?) {
    /** bytes downloaded so far including this part */
    public val downloaded: Long get() = offset + bytes.size
}

/** download part size: 512 kb divides 1 mb and keeps every part inside one 1 mb chunk */
public const val DOWNLOAD_PART_SIZE: Int = 512 * 1024

/**
 * downloads a file with `upload.getFile` in [DOWNLOAD_PART_SIZE] parts on a separate download
 * session, following `FILE_MIGRATE_X` to the dc that stores the file
 *
 * see https://core.telegram.org/api/files
 */
public fun TelegramClient.downloadFile(location: TypeInputFileLocation, dcId: Int? = null, size: Long? = null): Flow<FilePart> =
    flow {
        var dc = dcId ?: homeDcId
        var offset = 0L
        while (true) {
            val request = GetFile(location = location, offset = offset, limit = DOWNLOAD_PART_SIZE)
            val result = try {
                invokeOn(dc, request, TelegramClient.Kind.Download)
            } catch (e: MigrateException) {
                if (e.kind != "FILE") throw e
                dc = e.dcId
                continue
            }
            val bytes = when (result) {
                is File -> result.bytes
                is FileCdnRedirect -> throw MtProtoException("unexpected cdn redirect")
            }
            if (bytes.isNotEmpty()) emit(FilePart(offset, bytes, size))
            if (bytes.size < DOWNLOAD_PART_SIZE) break
            offset += bytes.size
        }
    }

/** downloads the current profile photo of [peer] (`photo_id` and `dc_id` come from its `UserProfilePhoto`/`ChatPhoto`) */
public fun TelegramClient.downloadProfilePhoto(peer: TypeInputPeer, photoId: Long, dcId: Int, big: Boolean = false): Flow<FilePart> =
    downloadFile(InputPeerPhotoFileLocation(big = big, peer = peer, photoId = photoId), dcId)
