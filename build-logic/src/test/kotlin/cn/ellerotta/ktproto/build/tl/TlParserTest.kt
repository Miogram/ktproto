package cn.ellerotta.ktproto.build.tl

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TlParserTest {
    @Test
    fun parsesConstructorWithFlags() {
        val c = TlParser.parseLine(
            "dcOption#18b7a10d flags:# ipv6:flags.0?true id:int ip_address:string secret:flags.10?bytes = DcOption;",
            isFunction = false,
        )!!
        assertEquals("dcOption", c.name)
        assertEquals(0x18b7a10d, c.id)
        assertEquals(listOf("flags", "ipv6", "id", "ip_address", "secret"), c.params.map { it.name })
        assertEquals(TlTypeRef.Nat, c.params[0].type)
        assertEquals(TlCondition("flags", 0), c.params[1].condition)
        assertEquals(TlTypeRef.Named("true", bare = true, args = emptyList()), c.params[1].type)
        assertEquals(TlCondition("flags", 10), c.params[4].condition)
        assertEquals(TlTypeRef.Named("DcOption", bare = false, args = emptyList()), c.result)
    }

    @Test
    fun parsesNegativeLookingIdsAndNamespaces() {
        val c = TlParser.parseLine("messages.getDialogs#a0f4cb4f limit:int = messages.Dialogs;", isFunction = true)!!
        assertEquals(0xa0f4cb4f.toInt(), c.id)
        assertEquals("messages", c.namespace)
        assertEquals("getDialogs", c.simpleName)
        assertTrue(c.isFunction)
    }

    @Test
    fun parsesGenericsAndVectors() {
        val c = TlParser.parseLine("invokeWithLayer#da9b0d0d {X:Type} layer:int query:!X = X;", isFunction = true)!!
        assertEquals(listOf("X"), c.typeParams)
        assertEquals(TlTypeRef.Bang("X"), c.params[1].type)
        val v = TlParser.parseType("Vector<Vector<long>>") as TlTypeRef.Named
        assertEquals("Vector", v.name)
        assertEquals("Vector", (v.args.single() as TlTypeRef.Named).name)
    }

    @Test
    fun parsesBareTypes() {
        val c = TlParser.parseLine("msg_container#73f1f8dc messages:vector<%Message> = MessageContainer;", false)!!
        val vector = c.params.single().type as TlTypeRef.Named
        assertTrue(vector.bare)
        assertEquals(TlTypeRef.Named("Message", bare = true, args = emptyList()), vector.args.single())
        val salt = TlParser.parseType("future_salt") as TlTypeRef.Named
        assertTrue(salt.bare)
    }

    @Test
    fun skipsBuiltins() {
        assertNull(TlParser.parseLine("int ? = Int;", false))
        assertNull(TlParser.parseLine("vector#1cb5c415 {t:Type} # [ t ] = Vector t;", false))
        assertNull(TlParser.parseLine("message msg_id:long seqno:int bytes:int body:Object = Message;", false))
    }

    @Test
    fun parsesSectionsAndLayer() {
        val schema = TlParser.parse(
            """
            // LAYER 7
            a#00000001 x:int = A;
            ---functions---
            f#00000002 = A;
            ---types---
            b#00000003 = B;
            """.trimIndent(),
        )
        assertEquals(7, schema.layer)
        assertEquals(listOf("a", "b"), schema.constructors.map { it.name })
        assertEquals(listOf("f"), schema.functions.map { it.name })
    }

    @Test
    fun rejectsGarbage() {
        assertFailsWith<IllegalArgumentException> { TlParser.parse("this is not tl") }
    }

    @Test
    fun rejectsTextThatCouldEscapeIntoGeneratedSource() {
        val lines = listOf(
            "a#1 = A*/fun x() {}/**;",
            "a#1 x:int = Vector<A>*/;",
            "a#1 = `A`;",
            "a#1 = A\$x;",
            "a#1 x:string = \"A\";",
            "a#1 `x`:int = A;",
            "a#1 x\$y:int = A;",
            "a#1 x:flags.0?\"int\" = A;",
            "a#1 x:fl\$ags.0?int = A;",
            "a#1 x:flags.32?int = A;",
            "a#1 x:!\$X = A;",
            "a#1 {\$X:Type} x:!X = X;",
            "a.b.c#1 = A;",
            "a#1 x:int = A\\u0041;",
            "a#1 = A ;  ",
        )
        for (line in lines.dropLast(1)) {
            assertFailsWith<IllegalArgumentException>(line) { TlParser.parse(line) }
        }
        assertEquals(listOf("a"), TlParser.parse(lines.last()).constructors.map { it.name })
        // the part after `//` is a comment and never reaches the output
        assertEquals("a#1 = A;", TlParser.parse("a#1 = A; // */ `\$\"").constructors.single().line)
    }

    @Test
    fun theCommittedSchemasPass() {
        // the strict grammar must not refuse a line telegram ships: an update of the schema would stop the build
        val schemas = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "schema") }.first { File(it, "api.tl").exists() }
        for (name in listOf("api.tl", "mtproto.tl", "secret.tl")) {
            assertTrue(TlParser.parse(File(schemas, name).readText()).constructors.isNotEmpty(), name)
        }
    }
}
