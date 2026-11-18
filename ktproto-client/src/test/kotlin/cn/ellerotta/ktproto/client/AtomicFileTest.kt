package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.client.secret.FileSecretChatStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** session, update state, peer and secret chat files: owner only, replaced in one rename */
class AtomicFileTest {
    private val dir: File = Files.createTempDirectory("ktproto").toFile()

    private fun File.mode(): Set<PosixFilePermission> = Files.getPosixFilePermissions(toPath())

    private val ownerOnly = PosixFilePermissions.fromString("rw-------")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun filesAndTheFoldersCreatedForThemAreTheOwnersOnly() = runTest {
        val file = File(File(dir, "ktproto"), "default.session")
        FileSessionStorage(file).save(StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to ByteArray(256) { 1 })))
        assertEquals(ownerOnly, file.mode(), "auth keys readable by other users of the machine")
        assertEquals(PosixFilePermissions.fromString("rwx------"), file.parentFile.mode())

        val chats = File(dir, "default.secret")
        FileSecretChatStorage(chats).save(7, byteArrayOf(1, 2, 3))
        assertEquals(listOf(ownerOnly), chats.listFiles()!!.map { it.mode() })
    }

    @Test
    fun aReadableOldFileAndAStaleTemporaryFileAreReplaced() = runTest {
        val file = File(dir, "default.updates")
        val temp = File(dir, "default.updates.tmp")
        for (it in listOf(file, temp)) {
            it.writeBytes(byteArrayOf(9))
            Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("rw-rw-rw-"))
        }
        AtomicFile(file).write(byteArrayOf(1, 2))
        assertContentEquals(byteArrayOf(1, 2), file.readBytes())
        assertEquals(ownerOnly, file.mode())
        assertFalse(temp.exists())
    }

    @Test
    fun concurrentWritesOfTwoWritersLeaveOneWholeFile() = runTest {
        // two storages of one file used to share the temporary file, and a failed rename deleted the file
        val file = File(dir, "default.peers")
        val writers = listOf(AtomicFile(file), AtomicFile(file))
        val contents = (1..20).map { n -> ByteArray(10_000) { n.toByte() } }
        contents.mapIndexed { i, bytes -> async(Dispatchers.IO) { writers[i % 2].write(bytes) } }.awaitAll()
        val bytes = file.readBytes()
        assertTrue(contents.any { it.contentEquals(bytes) })
        assertEquals(listOf("default.peers"), dir.list()!!.toList())
    }

    @Test
    fun copiesAKilledProcessLeftAreDeletedByTheNextWriteAndByALogout() = runTest {
        // security review 11-18, L19: with FileSessionStorage they hold plaintext auth keys
        val file = File(dir, "default.session")
        val storage = FileSessionStorage(file)
        val old = File(dir, "default.session.123456.tmp").apply { writeBytes(byteArrayOf(1)); setLastModified(System.currentTimeMillis() - 120_000) }
        val fresh = File(dir, "default.session.654321.tmp").apply { writeBytes(byteArrayOf(2)) }
        val other = File(dir, "other.session.111.tmp").apply { writeBytes(byteArrayOf(3)); setLastModified(System.currentTimeMillis() - 120_000) }
        storage.save(StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to ByteArray(256) { 1 })))
        assertFalse(old.exists(), "a copy a minute old")
        // another storage of the same file may still be writing it
        assertTrue(fresh.exists())
        storage.clear()
        assertFalse(fresh.exists(), "a logout leaves no copy")
        assertFalse(file.exists())
        assertTrue(other.exists(), "another file's copy")
    }
}
