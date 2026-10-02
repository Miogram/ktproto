package cn.ellerotta.ktproto.android

import cn.ellerotta.ktproto.client.FileSessionStorage
import cn.ellerotta.ktproto.client.FileUpdateStateStorage
import cn.ellerotta.ktproto.client.UpdateState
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
    fun updateStateNextToTheSession() = runTest {
        val dir = Files.createTempDirectory("ktproto").toFile()
        val storage = FileUpdateStateStorage(File(sessionFile(dir).parentFile, "default.updates"))
        val state = UpdateState(pts = 3, qts = 0, date = 1, seq = 2)
        storage.save(state)
        assertEquals(state, storage.load())
        assertEquals(listOf("default.updates"), File(dir, "ktproto").list()!!.toList())
        dir.deleteRecursively()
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
