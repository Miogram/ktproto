package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.functions.photos.UploadProfilePhoto
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.Document
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.InputPeerPhotoFileLocation
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.Photo
import cn.ellerotta.ktproto.api.types.UserProfilePhoto
import cn.ellerotta.ktproto.api.types.storage.FileJpeg
import cn.ellerotta.ktproto.api.types.upload.File as FilePart
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import cn.ellerotta.ktproto.api.types.photos.Photo as PhotosPhoto

class FilesTest {
    @TempDir
    lateinit var directory: File

    private fun file(name: String, size: Int, seed: Int): File = File(directory, name).apply { writeBytes(Random(seed).nextBytes(size)) }

    private fun document(cluster: FakeCluster) = Document(
        id = FakeCluster.FILE_ID,
        accessHash = 1,
        fileReference = cluster.fileReference,
        date = 0,
        mimeType = "application/octet-stream",
        size = cluster.fileBytes.size.toLong(),
        dcId = cluster.fileDcId,
        attributes = emptyList(),
    )

    @Test
    fun uploadsWithProgress() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val source = file("photo.jpg", 1_300_000, 1)
            val progress = mutableListOf<Long>()
            val uploaded = assertIs<InputFile>(upload(client, source) { done, _ -> progress += done })
            assertContentEquals(source.readBytes(), cluster.uploadedFile(uploaded.id, uploaded.parts))
            assertEquals(source.length(), progress.max())
        }
    }

    @Test
    fun aFailedUploadGoesOnWithTheMissingParts() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val source = file("video.mp4", 9 * 128 * 1024 + 1_000, 2)
            cluster.uploadPartErrors[5] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(400, "FILE_PART_INVALID")))
            val upload = ResumableUpload(client, source)
            assertFailsWith<RpcException> { upload.run() }
            val uploaded = assertIs<InputFile>(upload.run())
            assertContentEquals(source.readBytes(), cluster.uploadedFile(uploaded.id, uploaded.parts))
            val calls = cluster.uploadPartCalls.filterKeys { it.first == uploaded.id }.values
            assertTrue(calls.any { it == 1 }, "parts saved by the first run are not sent again")
        }
    }

    @Test
    fun downloadsWithProgressAndResumes() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val target = File(directory, "document.bin")
            var last = 0L
            download(client, document(cluster), target) { done, total ->
                assertEquals(cluster.fileBytes.size.toLong(), total)
                last = done
            }
            assertEquals(cluster.fileBytes.size.toLong(), last)
            assertContentEquals(cluster.fileBytes, target.readBytes())

            // a download that stopped after 300000 bytes goes on from there
            val partial = File(directory, "partial.bin").apply { writeBytes(cluster.fileBytes.copyOf(300_000)) }
            cluster.downloadedOffsets.clear()
            download(client, document(cluster), partial) { _, _ -> }
            assertContentEquals(cluster.fileBytes, partial.readBytes())
            assertTrue(cluster.downloadedOffsets.min() > 0)
        }
    }

    @Test
    fun setsAndDownloadsAProfilePhoto() = onCluster { cluster ->
        loggedIn(cluster) { client ->
            val jpeg = file("me.jpg", 50_000, 3)
            val rpc = cluster.dc(2).rpc
            var stored = ByteArray(0)
            rpc.on(UploadProfilePhoto.CONSTRUCTOR_ID) { request ->
                val file = UploadProfilePhoto.decode(request).file as InputFile
                stored = checkNotNull(cluster.uploadedFile(file.id, file.parts))
                FakeAnswer.Result(PhotosPhoto(Photo(id = 99, accessHash = 1, fileReference = ByteArray(0), date = 0, sizes = emptyList(), dcId = 2), emptyList()))
            }
            rpc.on(GetFile.CONSTRUCTOR_ID) { request ->
                val call = GetFile.decode(request)
                val location = call.location as InputPeerPhotoFileLocation
                check(location.photoId == 99L && location.big)
                val start = minOf(call.offset, stored.size.toLong()).toInt()
                FakeAnswer.Result(FilePart(type = FileJpeg, mtime = 0, bytes = stored.copyOfRange(start, minOf(start + call.limit, stored.size))))
            }
            val photo = setProfilePhoto(client, jpeg)
            assertContentEquals(jpeg.readBytes(), stored)
            val bytes = profilePhoto(client, InputPeerSelf, UserProfilePhoto(photoId = photo.id, dcId = photo.dcId))
            assertContentEquals(jpeg.readBytes(), bytes)
        }
    }
}
