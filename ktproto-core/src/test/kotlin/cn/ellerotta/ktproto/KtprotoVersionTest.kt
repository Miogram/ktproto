package cn.ellerotta.ktproto

import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KtprotoVersionTest {
    @Test
    fun versionIsTheGradleProperty() {
        val properties = Properties().apply { File("../gradle.properties").inputStream().use { load(it) } }
        assertEquals(properties.getProperty("version"), KtprotoVersion.VERSION)
    }

    @Test
    fun nameIsVersionCommitAndDirtyMark() {
        val commit = KtprotoVersion.COMMIT
        val expected = if (commit == null) KtprotoVersion.VERSION else "${KtprotoVersion.VERSION}-$commit" + if (KtprotoVersion.DIRTY) "-dirty" else ""
        assertEquals(expected, KtprotoVersion.NAME)
        if (commit == null) assertFalse(KtprotoVersion.DIRTY) else assertTrue(Regex("[0-9a-f]{7,}").matches(commit), commit)
    }
}
