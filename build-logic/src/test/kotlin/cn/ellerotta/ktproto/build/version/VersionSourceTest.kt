package cn.ellerotta.ktproto.build.version

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VersionSourceTest {
    @Test
    fun namesFollowTheGitState() {
        assertEquals("0.2.0-370a651", versionName("0.2.0", "370a651", dirty = false))
        assertEquals("0.2.0-370a651-dirty", versionName("0.2.0", "370a651", dirty = true))
        assertEquals("0.2.0", versionName("0.2.0", null, dirty = true))
    }

    @Test
    fun sourceHoldsEveryField() {
        val code = versionSource("0.2.0", "370a651", dirty = true)
        assertTrue("package cn.ellerotta.ktproto\n" in code)
        assertTrue("public const val NAME: String = \"0.2.0-370a651-dirty\"" in code)
        assertTrue("public const val VERSION: String = \"0.2.0\"" in code)
        assertTrue("public val COMMIT: String? = \"370a651\"" in code)
        assertTrue("public const val DIRTY: Boolean = true" in code)
    }

    @Test
    fun withoutGitTheVersionStandsAlone() {
        val code = versionSource("0.2.0", null, dirty = false)
        assertTrue("public const val NAME: String = \"0.2.0\"" in code)
        assertTrue("public val COMMIT: String? = null" in code)
        assertTrue("public const val DIRTY: Boolean = false" in code)
    }
}
