package cn.ellerotta.ktproto.build.tl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KotlinGeneratorTest {
    private fun generate(tl: String) = KotlinGenerator(TlParser.parse(tl), "p", "test.tl")

    @Test
    fun singleConstructorTypeHasNoInterface() {
        val files = generate("config#1 x:int = Config;").generate()
        val code = files.getValue("p/types/Config.kt")
        assertTrue("public class Config(" in code)
        assertTrue("sealed interface" !in code)
    }

    @Test
    fun multiConstructorTypeGetsSealedInterfaceWithDecoder() {
        val files = generate("a#1 = T;\nb#2 x:long = T;").generate()
        val code = files.getValue("p/types/TypeT.kt")
        assertTrue("public sealed interface TypeT" in code)
        assertTrue("public data object A" in code)
        assertTrue("public class B(" in code)
        assertTrue("p.types.B.CONSTRUCTOR_ID -> p.types.B.decodeBare(reader)" in code)
    }

    @Test
    fun functionsGoToNamespacePackages() {
        val files = generate("a#1 = A;\n---functions---\nhelp.getA#2 = A;\nfoo#3 {X:Type} q:!X = X;").generate()
        val help = files.getValue("p/functions/help/FunctionsHelp.kt")
        assertTrue("public data object GetA : cn.ellerotta.ktproto.tl.TlFunction<p.types.A>" in help)
        val root = files.getValue("p/functions/Functions.kt")
        assertTrue("public class Foo<X>(" in root)
        assertTrue("this.q.decodeResult(reader)" in root)
    }

    @Test
    fun objectReferencesAreSkippedTransitively() {
        val g = generate("box#1 o:Object = Box;\nholder#2 b:Box = Holder;\nok#3 = Ok;")
        assertEquals(listOf("ok"), g.supportedConstructors.map { it.name })
        assertEquals(setOf("box", "holder"), g.skipped.keys)
    }

    @Test
    fun keywordsAreEscapedAndReservedNamesRenamed() {
        val code = generate("a#1 in:int serialize:int = A;").generate().getValue("p/types/A.kt")
        assertTrue("public val `in`: kotlin.Int" in code)
        assertTrue("public val serializeValue: kotlin.Int" in code)
    }

    @Test
    fun caseInsensitiveClashesAreRejected() {
        assertFailsWith<IllegalArgumentException> { generate("ab#1 = X;\naB#2 = Y;") }
    }

    @Test
    fun constructorsWithAVectorFieldImplementItsInterface() {
        val tl = """
            userEmpty#1 id:long = User;
            user#2 id:long = User;
            ns.users#3 users:Vector<User> count:int = ns.Users;
            maybe#4 flags:# users:flags.0?Vector<User> = Maybe;
            ids#5 users:Vector<long> = Ids;
        """.trimIndent()
        val files = generate(tl).generate()
        val iface = files.getValue("p/types/WithUsers.kt")
        assertTrue("public interface WithUsers {" in iface)
        assertTrue("public val users: kotlin.collections.List<p.types.TypeUser>" in iface)
        val users = files.getValue("p/types/ns/Users.kt")
        assertTrue(") : cn.ellerotta.ktproto.tl.TlObject, p.types.WithUsers {" in users)
        assertTrue("override val users: kotlin.collections.List<p.types.TypeUser>," in users)
        assertTrue("WithUsers" !in files.getValue("p/types/Maybe.kt"))
        assertTrue("WithUsers" !in files.getValue("p/types/Ids.kt"))
        assertTrue("p/types/WithChats.kt" !in files)
    }

    @Test
    fun samplesCoverEveryCombinator() {
        val samples = generate("a#1 = T;\nb#2 x:flags.0?T flags:# = T;\n---functions---\nf#3 t:T = T;").generateSamples()
        val index = samples.getValue("p/samples/AllSamples.kt")
        assertTrue("\"a (min)\"" in index)
        assertTrue("\"b (full)\"" in index)
        assertTrue("\"f (full)\"" in index)
    }
}
