package cn.ellerotta.ktproto.build.publish

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KotlinCommentsTest {
    @Test
    fun removesLineBlockAndKdocComments() {
        val source = """
            |package p
            |
            |/** kdoc */
            |public fun f(): Int = 1 // trailing
            |
            |
            |/* block
            | * over lines */
            |internal val x = /* inline */ 2
            |""".trimMargin()
        assertEquals("package p\n\npublic fun f(): Int = 1\n\ninternal val x = 2\n", KotlinComments.strip(source))
    }

    @Test
    fun keepsStringsTemplatesCharsAndBacktickNames() {
        val source = "val a = \"// not a comment \${\"/* nor */\" + b} \$c\" // gone\n" +
            "val r = \"\"\"\n  /* raw */ // raw\n\"\"\"\nval ch = '/'\nfun `a // b`() {}\n"
        val expected = "val a = \"// not a comment \${\"/* nor */\" + b} \$c\"\n" +
            "val r = \"\"\"\n  /* raw */ // raw\n\"\"\"\nval ch = '/'\nfun `a // b`() {}\n"
        assertEquals(expected, KotlinComments.strip(source))
    }

    @Test
    fun nestedBlockCommentsAndGlue() {
        assertEquals("val x = a - -b\n", KotlinComments.strip("val x = a -/* /* nested */ */-b\n"))
        assertEquals("val y = a b\n", KotlinComments.strip("val y = a/**/b\n"))
    }

    @Test
    fun keepsALicenceHeaderAndRegionMarkers() {
        val source = "/* Copyright 2026 someone, licensed under the gpl */\npackage p\n// #region sample\nval x = 1\n// #endregion sample\n"
        assertEquals(source, KotlinComments.strip(source))
    }

    @Test
    fun aSourceWithoutCommentsIsReturnedAsItIs() {
        val source = "package p\nval s = \"a\"\n"
        assertSame(source, KotlinComments.strip(source))
    }

    @Test
    fun anUnterminatedStringFails() {
        assertFailsWith<KotlinComments.LexException> { KotlinComments.strip("val s = \"open\n") }
    }

    @Test
    fun everyKotlinSourceOfTheRepositoryStripsAndStaysStripped() {
        val root = File("..").canonicalFile
        val sources = root.listFiles().orEmpty().filter { it.name.startsWith("ktproto-") }
            .flatMap { File(it, "src").walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
        assertTrue(sources.size > 100, "found ${sources.size} sources under $root")
        for (file in sources) {
            val once = KotlinComments.strip(file.readText())
            assertEquals(once, KotlinComments.strip(once), file.path)
        }
    }
}
