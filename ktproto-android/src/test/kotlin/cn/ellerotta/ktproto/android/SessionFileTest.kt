package cn.ellerotta.ktproto.android

import cn.ellerotta.ktproto.client.FileSessionStorage
import cn.ellerotta.ktproto.client.StoredSession
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SessionFileTest {
    @Test
    fun sessionFileLayout() {
        val dir = File("/data/user/0/app/no_backup")
        assertEquals(File(dir, "ktproto/default.session"), sessionFile(dir))
        assertEquals(File(dir, "ktproto/work-2.session"), sessionFile(dir, "work-2"))
        assertFailsWith<IllegalArgumentException> { sessionFile(dir, "../x") }
        assertFailsWith<IllegalArgumentException> { sessionFile(dir, "") }
    }

    @Test
    fun storageRoundTrip() = runTest {
        val dir = Files.createTempDirectory("ktproto").toFile()
        val storage = FileSessionStorage(sessionFile(dir))
        assertNull(storage.load())
        val session = StoredSession(homeDcId = 2, testMode = true, authKeys = mapOf(2 to ByteArray(256) { 1 }), userId = 5)
        storage.save(session)
        assertEquals(session, storage.load())
        storage.clear()
        assertNull(storage.load())
        dir.deleteRecursively()
    }
}
