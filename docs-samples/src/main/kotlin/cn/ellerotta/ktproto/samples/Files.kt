package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.functions.photos.UploadProfilePhoto
import cn.ellerotta.ktproto.api.types.Document
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.Photo
import cn.ellerotta.ktproto.api.types.TypeInputFile
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.UserProfilePhoto
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.Upload
import cn.ellerotta.ktproto.client.UploadResume
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.client.downloadFile
import cn.ellerotta.ktproto.client.downloadProfilePhoto
import cn.ellerotta.ktproto.client.uploadFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

// #region upload
suspend fun upload(client: TelegramClient, file: File, onProgress: (uploaded: Long, total: Long) -> Unit): TypeInputFile {
    var uploaded: TypeInputFile? = null
    client.uploadFile(file.name, UploadSource.of(file)).collect { event ->
        when (event) {
            is Upload.Progress -> onProgress(event.uploaded, event.total)
            is Upload.Done -> uploaded = event.file
        }
    }
    return checkNotNull(uploaded)
}
// #endregion upload

// #region upload-resume
class ResumableUpload(private val client: TelegramClient, private val file: File) {
    private var fileId = 0L
    private var partSize = 0
    private val saved = mutableSetOf<Int>()

    /** uploads the file; after a failure, call it again to send only the parts telegram lacks */
    suspend fun run(): TypeInputFile {
        val resume = if (saved.isEmpty()) null else UploadResume(fileId, partSize, saved.toSet())
        var uploaded: TypeInputFile? = null
        client.uploadFile(file.name, UploadSource.of(file), resume = resume).collect { event ->
            when (event) {
                is Upload.Progress -> {
                    if (event.fileId != fileId) saved.clear() // started over under a new file id
                    fileId = event.fileId
                    if (event.part >= 0) {
                        partSize = event.partSize
                        saved += event.part
                    }
                }
                is Upload.Done -> uploaded = event.file
            }
        }
        return checkNotNull(uploaded)
    }
}
// #endregion upload-resume

// #region download
suspend fun download(client: TelegramClient, document: Document, target: File, onProgress: (downloaded: Long, total: Long) -> Unit) {
    val location = InputDocumentFileLocation(document.id, document.accessHash, document.fileReference, thumbSize = "")
    withContext(Dispatchers.IO) {
        val offset = if (target.exists()) target.length() else 0L // goes on where an earlier run stopped
        FileOutputStream(target, true).use { out ->
            client.downloadFile(location, dcId = document.dcId, size = document.size, offset = offset).collect { part ->
                out.write(part.bytes)
                onProgress(part.downloaded, document.size)
            }
        }
    }
}
// #endregion download

// #region profile-photo
suspend fun setProfilePhoto(client: TelegramClient, jpeg: File): Photo {
    val file = upload(client, jpeg) { _, _ -> }
    return client.invoke(UploadProfilePhoto(file = file)).photo as Photo
}
// #endregion profile-photo

// #region download-profile-photo
suspend fun profilePhoto(client: TelegramClient, peer: TypeInputPeer, photo: UserProfilePhoto): ByteArray =
    client.downloadProfilePhoto(peer, photo.photoId, photo.dcId, big = true)
        .fold(ByteArrayOutputStream()) { out, part -> out.apply { write(part.bytes) } }
        .toByteArray()
// #endregion download-profile-photo
