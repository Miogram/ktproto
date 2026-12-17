package cn.ellerotta.ktproto.build.tl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KotlinGeneratorTest {
    private fun generate(tl: String) = KotlinGenerator(TlParser.parse(tl), "p", "test.tl")
    private fun generate(tl: String, legacy: String) = KotlinGenerator(TlParser.parse(tl), "p", "test.tl", legacy = TlParser.parse(legacy).constructors)

    // the marks of the fields in the field table of [className] in [code]: `#` hidden, `+` a phone, empty when printed as it is
    private fun fieldMarks(code: String, className: String): Map<String, String> {
        val shape = requireNotNull(Regex("kotlin\\.arrayOf\\(\"$className\\(([^\"]*)\"").find(code)) { "no field table of $className" }
        return shape.groupValues[1].split(',').associate { it.trimStart('#', '+') to it.takeWhile { c -> c == '#' || c == '+' } }
    }

    @Test
    fun aLegacyConstructorOfASealedTypeDecodesAsTheCurrentOne() {
        val code = generate("a#1 flags:# x:flags.0?int y:flags.1?int = T;\nb#2 = T;", "a#9 flags:# x:flags.0?int = T;").generate().getValue("p/types/TypeT.kt")
        assertTrue("            9 -> p.types.A.decodeBare(reader)" in code, code)
        assertTrue("CONSTRUCTOR_ID, 9 -> decodeBare(reader)" in code, "the constructor's own decoder takes it too")
    }

    @Test
    fun aLegacyConstructorOfALoneTypeDecodesAsTheCurrentOne() {
        val code = generate("c#1 flags:# x:flags.0?int y:flags.1?Vector<int> = C;", "c#5 flags:# x:flags.0?int = C;").generate().getValue("p/types/C.kt")
        assertTrue("CONSTRUCTOR_ID, 5 -> decodeBare(reader)" in code, code)
    }

    @Test
    fun aLegacyConstructorWhoseBytesReadOtherwiseIsRejected() {
        val current = "a#1 flags:# x:flags.0?int y:flags.1?int z:int t:flags.1?true = T;\nb#2 = T;"
        for (old in listOf(
            "a#9 flags:# x:flags.0?int = T;", // a field without a flag missing
            "a#9 flags:# x:flags.0?long z:int = T;", // a field of another type
            "a#9 flags:# z:int x:flags.0?int = T;", // fields in another order
            "a#9 flags:# x:flags.0?int z:int t:flags.1?true = T;", // a bit an old field sets, which the current constructor reads a skipped field for
            "a#9 flags:# x:flags.0?int z:int = U;", // another type
            "d#9 z:int = T;", // no current constructor of the name
            "a#1 flags:# x:flags.0?int z:int = T;", // the current id
            "a#2 flags:# x:flags.0?int z:int = T;", // the id of another constructor
        )) {
            assertFailsWith<IllegalArgumentException>(old) { generate(current, old).generate() }
        }
        generate(current, "a#9 flags:# x:flags.0?int z:int = T;").generate()
    }

    @Test
    fun singleConstructorTypeHasNoInterface() {
        val files = generate("config#1 x:int = Config;").generate()
        val code = files.getValue("p/types/Config.kt")
        assertTrue("public class Config(" in code)
        assertTrue("sealed class" !in code)
        assertTrue(") : cn.ellerotta.ktproto.tl.TlCombinator() {" in code)
    }

    @Test
    fun aLoneConstructorOutsideItsTypesNamespaceKeepsItsOwnPackage() {
        val files = generate("walletStaking#1 x:int = wallet.Staking;\n---functions---\nwallet.stake#2 = wallet.Staking;").generate()
        assertTrue("public class WalletStaking(" in files.getValue("p/types/WalletStaking.kt"))
        assertTrue("public object Stake : cn.ellerotta.ktproto.tl.TlMethod<p.types.WalletStaking>()" in files.getValue("p/functions/wallet/FunctionsWallet.kt"))
    }

    @Test
    fun aSealedTypeSpreadOverNamespacesIsRejected() {
        assertFailsWith<IllegalArgumentException> { generate("a#1 = ns.T;\nns.b#2 = ns.T;").generate() }
    }

    @Test
    fun multiConstructorTypeGetsSealedInterfaceWithDecoder() {
        val files = generate("a#1 = T;\nb#2 x:long = T;").generate()
        val code = files.getValue("p/types/TypeT.kt")
        assertTrue("public sealed class TypeT : cn.ellerotta.ktproto.tl.TlCombinator() {" in code)
        assertTrue("public object A : p.types.TypeT(), TlDecoder<A>" in code, code)
        assertTrue("override fun tlFields(): kotlin.Array<kotlin.Any?> = kotlin.arrayOf(\"A\")" in code)
        assertTrue("public class B(\n    public val x: kotlin.Long,\n) : p.types.TypeT() {" in code)
        assertTrue("override fun tlFields(): kotlin.Array<kotlin.Any?> = kotlin.arrayOf(\"B(x\", this.x)" in code)
        assertTrue("p.types.B.CONSTRUCTOR_ID -> p.types.B.decodeBare(reader)" in code)
    }

    @Test
    fun functionsGoToNamespacePackages() {
        val files = generate("a#1 = A;\n---functions---\nhelp.getA#2 = A;\nfoo#3 {X:Type} q:!X = X;").generate()
        val help = files.getValue("p/functions/help/FunctionsHelp.kt")
        assertTrue("public object GetA : cn.ellerotta.ktproto.tl.TlMethod<p.types.A>(), TlDecoder<GetA>" in help)
        val root = files.getValue("p/functions/Functions.kt")
        assertTrue("public class Foo<X>(\n    public val q: cn.ellerotta.ktproto.tl.TlFunction<X>,\n) : cn.ellerotta.ktproto.tl.TlMethod<X>() {" in root, root)
        assertTrue("this.q.decodeResult(reader)" in root)
    }

    @Test
    fun functionsKnowTheirSchemaNameAndWrappersTheirQuery() {
        val files = generate("a#1 = A;\n---functions---\nhelp.getA#2 = A;\nchannels.getB#4 x:int = A;\ninvokeWithLayer#3 {X:Type} layer:int query:!X = X;").generate()
        val help = files.getValue("p/functions/help/FunctionsHelp.kt")
        assertTrue("override val methodName: kotlin.String get() = \"help.getA\"" in help)
        assertTrue("wrappedQuery" !in help)
        val channels = files.getValue("p/functions/channels/FunctionsChannels.kt")
        assertTrue("override val methodName: kotlin.String get() = \"channels.getB\"" in channels)
        val root = files.getValue("p/functions/Functions.kt")
        assertTrue("override val methodName: kotlin.String get() = \"invokeWithLayer\"" in root)
        assertTrue("override val wrappedQuery: cn.ellerotta.ktproto.tl.TlFunction<X> get() = this.query" in root)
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
        assertTrue(") : cn.ellerotta.ktproto.tl.TlCombinator(), p.types.WithUsers {" in users)
        assertTrue("override val users: kotlin.collections.List<p.types.TypeUser>," in users)
        assertTrue("WithUsers" !in files.getValue("p/types/Maybe.kt"))
        assertTrue("WithUsers" !in files.getValue("p/types/Ids.kt"))
        assertTrue("p/types/WithChats.kt" !in files)
    }

    @Test
    fun recoverableTypesGetAStandInAndVectorsThatSkipIt() {
        val tl = """
            messageEmpty#1 flags:# id:int = Message;
            message#2 flags:# out:flags.1?true flags2:# id:int text:string = Message;
            page#3 flags:# count:flags.0?int messages:Vector<Message> big:flags.1?true users:Vector<long> = Page;
            tail#4 messages:Vector<Message> date:int = Tail;
        """.trimIndent()
        val generator = KotlinGenerator(TlParser.parse(tl), "p", "test.tl", recoverableTypes = listOf(RecoverableType("Message", listOf("id", "out"))))
        val files = generator.generate()
        val type = files.getValue("p/types/TypeMessage.kt")
        assertTrue("public companion object : cn.ellerotta.ktproto.tl.TlRecoverableDecoder<TypeMessage>" in type)
        assertTrue("public class Undecodable(public val bytes: kotlin.ByteArray, public val unknownConstructorId: kotlin.Int) : TypeMessage() {" in type)
        assertTrue("p.types.MessageEmpty.CONSTRUCTOR_ID -> intAt(8)" in type)
        assertTrue("p.types.Message.CONSTRUCTOR_ID -> intAt(12)" in type)
        assertTrue("p.types.Message.CONSTRUCTOR_ID -> ((intAt(4) ?: 0) and (1 shl 1)) != 0" in type)
        assertTrue("reader.readVector(p.types.TypeMessage, followedByVector = true)" in files.getValue("p/types/Page.kt"))
        assertTrue("reader.readVector(p.types.TypeMessage, followedByVector = false)" in files.getValue("p/types/Tail.kt"))
    }

    @Test
    fun samplesCoverEveryCombinator() {
        val samples = generate("a#1 = T;\nb#2 x:flags.0?T flags:# = T;\n---functions---\nf#3 t:T = T;").generateSamples()
        val index = samples.getValue("p/samples/AllSamples.kt")
        assertTrue("\"a (min)\"" in index)
        assertTrue("\"b (full)\"" in index)
        assertTrue("\"f (full)\"" in index)
    }

    @Test
    fun secretFieldsAreHiddenAndPhonesMaskedInToString() {
        val code = generate("login#1 flags:# phone:string phone_code_hash:string token:flags.0?bytes file_reference:bytes id:long = Login;")
            .generate().getValue("p/types/Login.kt")
        val table = "kotlin.arrayOf(\"Login(+phone,#phoneCodeHash,#token,#fileReference,id\", this.phone, this.phoneCodeHash, this.token, this.fileReference, this.id)"
        assertTrue(table in code, code)
    }

    @Test
    fun fileKeysOfSecretMediaAreHiddenButNamedKeysAreNot() {
        val code = generate("media#1 key:bytes iv:bytes size:int = Media;\nentry#2 key:string = Entry;").generate()
        assertEquals(mapOf("key" to "#", "iv" to "#", "size" to ""), fieldMarks(code.getValue("p/types/Media.kt"), "Media"))
        assertEquals(mapOf("key" to ""), fieldMarks(code.getValue("p/types/Entry.kt"), "Entry"))
    }

    @Test
    fun cdnKeysInviteHashesSlugsAndStartParametersAreHidden() {
        val tl = """
            upload.fileCdnRedirect#f18cda44 dc_id:int file_token:bytes encryption_key:bytes encryption_iv:bytes = upload.File;
            invite#2 hash:string = Invite;
            list#3 hash:long = List;
            gift#4 flags:# slug:string gift_code_slug:flags.0?string = Gift;
            ---functions---
            messages.startBot#e6df7378 random_id:long start_param:string = Invite;
            account.invalidateSignInCodes#ca8ae8ba codes:Vector<string> = Invite;
            payments.assign#5 receipt:bytes = Invite;
        """.trimIndent()
        val code = generate(tl).generate().values.joinToString("\n")
        fun hidden(className: String, vararg names: String) = names.all { fieldMarks(code, className)[it] == "#" }
        assertTrue(hidden("FileCdnRedirect", "encryptionKey", "encryptionIv"), "the key and iv of a cdn file")
        assertTrue(hidden("Invite", "hash"), "an invite hash")
        assertEquals("", fieldMarks(code, "List")["hash"], "a list hash is no secret")
        assertTrue(hidden("Gift", "slug", "giftCodeSlug"), "gift slugs")
        assertTrue(hidden("StartBot", "startParam"), "a bot start parameter")
        assertTrue(hidden("InvalidateSignInCodes", "codes"), "login codes")
        assertTrue(hidden("Assign", "receipt"), "a store receipt")
    }

    @Test
    fun inviteLinksPayloadsMatchCodesAndEverySlugAreHidden() {
        val tl = """
            groupCall#1 invite_link:string = GroupCall;
            subscription#2 flags:# chat_invite_hash:flags.0?string invoiceslug:flags.1?string = Subscription;
            payment#3 payload:bytes bot_payload:bytes = Payment;
            intent#4 digital_credential_payload:string = Intent;
            urlAuth#5 flags:# match_codes:flags.0?Vector<string> = UrlAuth;
            sentCodeTypeSmsWord#6 flags:# beginning:flags.0?string = SentCodeType;
            ---functions---
            phone.joinGroupCall#7 invite_hash:string = GroupCall;
            messages.checkUrlAuthMatchCode#8 url:string match_code:string = UrlAuth;
        """.trimIndent()
        val code = generate(tl).generate().values.joinToString("\n")
        fun hidden(className: String, vararg names: String) = names.all { fieldMarks(code, className)[it] == "#" }
        assertTrue(hidden("GroupCall", "inviteLink") && hidden("JoinGroupCall", "inviteHash"), "a group call invite")
        assertTrue(hidden("Subscription", "chatInviteHash"), "a chat invite hash")
        assertTrue(hidden("Subscription", "invoiceslug"), "a slug without an underscore")
        assertTrue(hidden("Payment", "payload", "botPayload"), "invoice and bot payloads")
        assertTrue(hidden("Intent", "digitalCredentialPayload"), "a digital credential request")
        assertTrue(hidden("UrlAuth", "matchCodes") && hidden("CheckUrlAuthMatchCode", "matchCode"), "url login match codes")
        assertTrue(hidden("SentCodeTypeSmsWord", "beginning"), "the first letters of a login word")
    }

    @Test
    fun aLineThatCouldLeaveTheKdocIsRefusedByTheGeneratorToo() {
        val schema = TlParser.parse("config#1 x:int = Config;")
        for (line in listOf("config#1 x:int = Config; */ fun x() {} /**", "config#1 x:int = `Config`;", "config#1 x:int = \"\$x\";")) {
            val bad = schema.copy(constructors = schema.constructors.map { it.copy(line = line) })
            assertFailsWith<IllegalArgumentException>(line) { KotlinGenerator(bad, "p", "test.tl").generate() }
        }
    }
}
