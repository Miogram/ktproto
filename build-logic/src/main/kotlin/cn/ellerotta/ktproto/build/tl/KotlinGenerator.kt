package cn.ellerotta.ktproto.build.tl

/**
 * an interface implemented by every constructor with a required `field:Vector<elementType>`, so
 * code can read the field from any result with one cast instead of a `when` over the schema
 */
data class FieldInterface(val name: String, val field: String, val elementType: String)

/**
 * a type whose elements in vectors may stand in as `Type<Name>.Undecodable` when they hold an
 * unknown constructor; [fields] are the `int` and `true` fields the stand-in reads where a
 * constructor has them at a fixed offset
 */
data class RecoverableType(val type: String, val fields: List<String>)

/**
 * generates Kotlin sources from a [TlSchema]; each [legacy] constructor, an earlier layer's form of a current one, decodes
 * as the constructor of its name, which reads its bytes exactly (fields added behind flags only), so tl bytes stored by
 * an earlier layer still read
 */
class KotlinGenerator(
    private val schema: TlSchema,
    private val basePackage: String,
    private val sourceName: String,
    fieldInterfaces: List<FieldInterface> = DEFAULT_FIELD_INTERFACES,
    recoverableTypes: List<RecoverableType> = DEFAULT_RECOVERABLE_TYPES,
    legacy: List<TlCombinator> = emptyList(),
) {
    private val runtimePackage = "cn.ellerotta.ktproto.tl"

    /** constructors handled by the runtime itself */
    private val builtinConstructors = setOf("boolFalse", "boolTrue", "true")
    private val primitives = setOf("int", "long", "double", "string", "bytes", "int128", "int256")

    private val constructorsByName: Map<String, TlCombinator>
    private val constructorsByType: Map<String, List<TlCombinator>>

    /** constructors and functions that are generated */
    val supportedConstructors: List<TlCombinator>
    val supportedFunctions: List<TlCombinator>

    /** names of skipped combinators with the reason */
    val skipped: Map<String, String>

    /** field interfaces whose element type is generated */
    private val fieldInterfaces: List<FieldInterface>

    /** recoverable types with more than one generated constructor, by name */
    private val recoverableTypes: Map<String, RecoverableType>

    /** types that can hold themselves through some chain of fields (`RichText`, `PageBlock`, `JSONValue`) */
    private val recursiveTypes: Set<String>

    /** the ids of earlier layers' forms of a constructor, by its name */
    private val legacyIds: Map<String, List<Int>>

    init {
        val all = schema.constructors.filter { it.name !in builtinConstructors && it.result.nameOrNull() != "Object" }
        var current = all
        val skippedMap = LinkedHashMap<String, String>()
        schema.constructors.filter { it.result.nameOrNull() == "Object" }
            .forEach { skippedMap[it.name] = "result type Object is handled by the runtime" }
        // fixed point: drop constructors that reference unsupported types until nothing changes
        while (true) {
            val byName = current.associateBy { it.name }
            val byType = current.groupBy { (it.result as TlTypeRef.Named).name }
            val next = current.filter { c ->
                val reason = c.params.firstNotNullOfOrNull { unsupportedReason(it.type, c, byName, byType) }
                if (reason != null) skippedMap[c.name] = reason
                reason == null
            }
            if (next.size == current.size) break
            current = next
        }
        constructorsByName = current.associateBy { it.name }
        constructorsByType = current.groupBy { (it.result as TlTypeRef.Named).name }
        supportedConstructors = current
        supportedFunctions = schema.functions.filter { f ->
            val reason = (f.params.map { it.type } + f.result)
                .firstNotNullOfOrNull { unsupportedReason(it, f, constructorsByName, constructorsByType) }
            if (reason != null) skippedMap[f.name] = reason
            reason == null
        }
        skipped = skippedMap
        this.fieldInterfaces = fieldInterfaces.filter { it.elementType in constructorsByType }
        this.recoverableTypes = recoverableTypes.filter { (constructorsByType[it.type]?.size ?: 0) > 1 }.associateBy { it.type }
        recursiveTypes = findRecursiveTypes()
        checkNameClashes()
        legacyIds = legacy.groupBy({ it.name }, { checkedLegacy(it) })
    }

    /** the id of an earlier layer's constructor [old], checked to read old bytes as the current constructor of its name reads them */
    private fun checkedLegacy(old: TlCombinator): Int {
        val current = requireNotNull(constructorsByName[old.name]) { "legacy ${old.name} has no generated constructor of that name" }
        require(!old.isFunction && old.typeParams.isEmpty() && old.result == current.result) { "legacy ${old.name} is no constructor of ${current.result}" }
        require(supportedConstructors.none { it.id == old.id }) { "legacy ${old.name} has the id of a current constructor" }
        // the current fields are the old ones in order with optional ones added, whose bits no old field sets
        val oldBits = old.params.mapNotNullTo(HashSet()) { it.condition }
        var next = 0
        for (param in current.params) {
            if (next < old.params.size && param == old.params[next]) {
                next++
            } else {
                require(param.condition != null && param.condition !in oldBits) { "legacy ${old.name} reads otherwise at ${param.name}" }
            }
        }
        require(next == old.params.size) { "legacy ${old.name} has fields the current constructor lacks" }
        return old.id
    }

    private fun legacyOf(c: TlCombinator): List<Int> = if (c.isFunction) emptyList() else legacyIds[c.name].orEmpty()

    private fun findRecursiveTypes(): Set<String> {
        val edges = constructorsByType.mapValues { (_, cs) -> cs.flatMapTo(HashSet()) { c -> c.params.flatMap { referencedTypes(it.type) } } }
        return edges.keys.filterTo(HashSet()) { start ->
            val seen = HashSet<String>()
            val stack = ArrayDeque(edges[start].orEmpty())
            while (stack.isNotEmpty()) {
                val type = stack.removeLast()
                if (type == start) return@filterTo true
                if (seen.add(type)) stack.addAll(edges[type].orEmpty())
            }
            false
        }
    }

    private fun referencedTypes(type: TlTypeRef): List<String> = when (type) {
        is TlTypeRef.Named -> when {
            type.name == "Vector" || type.name == "vector" -> type.args.flatMap { referencedTypes(it) }
            type.bare && type.name in constructorsByName -> listOf((constructorsByName.getValue(type.name).result as TlTypeRef.Named).name)
            else -> listOf(type.name)
        }
        else -> emptyList()
    }

    /** field interfaces [c] implements */
    private fun fieldInterfacesOf(c: TlCombinator): List<FieldInterface> {
        if (c.isFunction || c.typeParams.isNotEmpty()) return emptyList()
        return fieldInterfaces.filter { fi -> c.params.any { p -> p.name == fi.field && p.condition == null && isVectorOf(p.type, fi.elementType) } }
    }

    private fun isVectorOf(type: TlTypeRef, element: String): Boolean {
        val vector = type as? TlTypeRef.Named ?: return false
        val arg = vector.args.singleOrNull() as? TlTypeRef.Named ?: return false
        return vector.name == "Vector" && !vector.bare && arg.name == element && !arg.bare
    }

    private fun fieldInterfaceFq(fi: FieldInterface) = pkg("types", null) + "." + fi.name

    private fun TlTypeRef.nameOrNull(): String? = (this as? TlTypeRef.Named)?.name

    private fun unsupportedReason(
        type: TlTypeRef,
        owner: TlCombinator,
        byName: Map<String, TlCombinator>,
        byType: Map<String, List<TlCombinator>>,
    ): String? = when (type) {
        TlTypeRef.Nat -> null
        is TlTypeRef.Bang -> if (type.param in owner.typeParams && owner.isFunction) null else "unsupported !${type.param}"
        is TlTypeRef.Named -> when {
            type.name in owner.typeParams -> if (owner.isFunction) null else "generic constructor"
            type.name == "Vector" || type.name == "vector" ->
                type.args.singleOrNull()?.let { unsupportedReason(it, owner, byName, byType) }
                    ?: if (type.args.size != 1) "vector without argument" else null
            type.name in primitives || type.name == "Bool" || type.name == "true" -> null
            type.name == "Object" -> "references Object"
            type.bare && type.name.substringAfterLast('.').first().isLowerCase() ->
                if (type.name in byName) null else "unknown bare constructor ${type.name}"
            type.bare -> if (byType[type.name]?.size == 1) null else "bare %${type.name} needs exactly one constructor"
            else -> if (byType[type.name].isNullOrEmpty()) "unknown type ${type.name}" else null
        }
    }

    // ---------------------------------------------------------------- naming

    private fun pascal(name: String): String =
        name.split('_').filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

    private fun camel(name: String): String {
        val parts = name.split('_').filter { it.isNotEmpty() }
        val joined = parts.first() + parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
        val safe = if (joined in reservedMembers) joined + "Value" else joined
        return escape(safe)
    }

    private val reservedMembers = setOf(
        "constructorId", "serialize", "serializeBare", "decodeResult", "equals", "hashCode", "toString",
        "CONSTRUCTOR_ID", "Companion", "decode", "decodeBare", "writer", "reader", "methodName", "wrappedQuery",
    )

    private val keywords = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface",
        "is", "null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias",
        "typeof", "val", "var", "when", "while",
    )

    private fun escape(name: String) = if (name in keywords) "`$name`" else name

    private fun pkg(kind: String, namespace: String?) =
        listOfNotNull(basePackage, kind, namespace).joinToString(".")

    private fun constructorPackage(c: TlCombinator) = pkg("types", c.namespace)
    private fun constructorClass(c: TlCombinator) = pascal(c.simpleName)
    private fun constructorFq(c: TlCombinator) = constructorPackage(c) + "." + constructorClass(c)

    private fun typeNamespace(type: String) = type.substringBeforeLast('.', "").ifEmpty { null }
    private fun typeInterface(type: String) = "Type" + pascal(type.substringAfterLast('.'))
    private fun typeInterfaceFq(type: String) = pkg("types", typeNamespace(type)) + "." + typeInterface(type)

    private fun functionPackage(f: TlCombinator) = pkg("functions", f.namespace)
    private fun functionClass(f: TlCombinator) = pascal(f.simpleName)

    private fun isSingle(type: String) = constructorsByType.getValue(type).size == 1

    /** kotlin class used for a boxed reference to [type] */
    private fun boxedFq(type: String): String =
        if (isSingle(type)) constructorFq(constructorsByType.getValue(type).single()) else typeInterfaceFq(type)

    private fun bareConstructor(type: TlTypeRef.Named): TlCombinator =
        if (type.name.substringAfterLast('.').first().isLowerCase()) constructorsByName.getValue(type.name)
        else constructorsByType.getValue(type.name).single()

    private fun isObjectLike(c: TlCombinator) = c.params.isEmpty() && c.typeParams.isEmpty()

    private fun checkNameClashes() {
        val seen = HashMap<String, String>()
        fun add(fq: String, what: String) {
            val key = fq.lowercase()
            val previous = seen.put(key, what)
            require(previous == null) { "generated name clash for $fq: $previous and $what" }
        }
        supportedConstructors.forEach { add(constructorFq(it), it.name) }
        constructorsByType.filterValues { it.size > 1 }.keys.forEach { add(typeInterfaceFq(it), "type $it") }
        supportedFunctions.forEach { add(functionPackage(it) + "." + functionClass(it), it.name) }
        fieldInterfaces.forEach { add(fieldInterfaceFq(it), "interface ${it.name}") }
    }

    // ---------------------------------------------------------------- types and expressions

    private fun kotlinType(type: TlTypeRef, owner: TlCombinator): String = when (type) {
        TlTypeRef.Nat -> "kotlin.Int"
        is TlTypeRef.Bang -> "$runtimePackage.TlFunction<${type.param}>"
        is TlTypeRef.Named -> when (type.name) {
            in owner.typeParams -> type.name
            "int" -> "kotlin.Int"
            "long" -> "kotlin.Long"
            "double" -> "kotlin.Double"
            "string" -> "kotlin.String"
            "bytes", "int128", "int256" -> "kotlin.ByteArray"
            "Bool", "true" -> "kotlin.Boolean"
            "Vector", "vector" -> "kotlin.collections.List<${kotlinType(type.args.single(), owner)}>"
            else -> if (type.bare) constructorFq(bareConstructor(type)) else boxedFq(type.name)
        }
    }

    private fun writeExpr(type: TlTypeRef, value: String, depth: Int): String = when (type) {
        TlTypeRef.Nat -> "writer.writeInt($value)"
        is TlTypeRef.Bang -> "$value.serialize(writer)"
        is TlTypeRef.Named -> when (type.name) {
            "int" -> "writer.writeInt($value)"
            "long" -> "writer.writeLong($value)"
            "double" -> "writer.writeDouble($value)"
            "string" -> "writer.writeString($value)"
            "bytes" -> "writer.writeBytes($value)"
            "int128" -> "writer.writeInt128($value)"
            "int256" -> "writer.writeInt256($value)"
            "Bool" -> "writer.writeBool($value)"
            "Vector", "vector" -> {
                val e = "e$depth"
                val fn = if (type.name == "Vector") "writeVector" else "writeBareVector"
                "writer.$fn($value) { $e -> ${writeExpr(type.args.single(), e, depth + 1)} }"
            }
            else -> if (type.bare) "$value.serializeBare(writer)" else "$value.serialize(writer)"
        }
    }

    private fun readExpr(type: TlTypeRef, followedByVector: Boolean = false): String = when (type) {
        TlTypeRef.Nat -> "reader.readInt()"
        is TlTypeRef.Bang -> error("generic values cannot be decoded")
        is TlTypeRef.Named -> when (type.name) {
            "int" -> "reader.readInt()"
            "long" -> "reader.readLong()"
            "double" -> "reader.readDouble()"
            "string" -> "reader.readString()"
            "bytes" -> "reader.readBytes()"
            "int128" -> "reader.readInt128()"
            "int256" -> "reader.readInt256()"
            "Bool" -> "reader.readBool()"
            "Vector" -> {
                val element = type.args.single() as? TlTypeRef.Named
                if (element != null && !element.bare && element.name in recoverableTypes) {
                    "reader.readVector(${typeInterfaceFq(element.name)}, followedByVector = $followedByVector)"
                } else {
                    "reader.readVector { ${readExpr(type.args.single())} }"
                }
            }
            "vector" -> "reader.readBareVector { ${readExpr(type.args.single())} }"
            else -> if (type.bare) "${constructorFq(bareConstructor(type))}.decodeBare(reader)"
            else "${boxedFq(type.name)}.decode(reader)"
        }
    }

    private fun resultExpr(f: TlCombinator): String {
        val result = f.result as TlTypeRef.Named
        if (result.name in f.typeParams) {
            val query = f.params.first { (it.type as? TlTypeRef.Bang)?.param == result.name }
            return "this.${camel(query.name)}.decodeResult(reader)"
        }
        return readExpr(result)
    }

    // the schema name for errors and logs; a wrapper (`invokeWithLayer`, `initConnection`) names the call it carries too
    private fun StringBuilder.methodMembers(f: TlCombinator) {
        append("\n    /** @suppress */\n    override val methodName: kotlin.String get() = \"${f.name}\"\n")
        val result = f.result as TlTypeRef.Named
        if (result.name !in f.typeParams) return
        val query = f.params.first { (it.type as? TlTypeRef.Bang)?.param == result.name }
        append("\n    override val wrappedQuery: $runtimePackage.TlFunction<${result.name}> get() = this.${camel(query.name)}\n")
    }

    // ---------------------------------------------------------------- fields

    private class Field(
        val param: TlParam,
        val name: String,
        val isFlags: Boolean,
        val isTrueFlag: Boolean,
    )

    private fun fields(c: TlCombinator): List<Field> {
        val flagNames = c.params.mapNotNull { it.condition?.flagsField }.toSet()
        return c.params.map { p ->
            Field(
                param = p,
                name = camel(p.name),
                isFlags = p.type == TlTypeRef.Nat && p.name in flagNames,
                isTrueFlag = p.condition != null && (p.type as? TlTypeRef.Named)?.name == "true",
            )
        }
    }

    private fun propertyType(f: Field, owner: TlCombinator): String {
        val base = kotlinType(f.param.type, owner)
        return if (f.param.condition != null && !f.isTrueFlag) "$base?" else base
    }

    private fun flagsLocal(name: String) = "f_${camel(name).trim('`')}"

    // ---------------------------------------------------------------- emitters

    private fun StringBuilder.header(pkg: String) {
        append("// generated from $sourceName by the ktproto tl generator, do not edit\n")
        append("@file:Suppress(\"RedundantVisibilityModifier\", \"unused\", \"LocalVariableName\", \"ClassName\")\n\n")
        append("package $pkg\n\n")
        append("import $runtimePackage.TlDecodeException\n")
        append("import $runtimePackage.TlDecoder\n")
        append("import $runtimePackage.TlReader\n")
        append("import $runtimePackage.TlWriter\n\n")
    }

    private fun docLink(kind: String, name: String) = "https://core.telegram.org/$kind/$name"

    private fun StringBuilder.kdoc(c: TlCombinator, kind: String) {
        // the parser refuses these already (journal 0180); checked again where schema text becomes source: a `/` could
        // end the comment, a backtick the code span, and `$`, quotes and backslashes have meaning in kotlin source
        require(c.line.none { it in "/`\$\"\\\n\r" }) { "schema line not fit for a comment: ${c.line}" }
        append("/**\n")
        append(" * `${c.line}`\n")
        append(" *\n")
        append(" * see ${docLink(kind, c.name)}\n")
        append(" */\n")
    }

    private fun typeText(t: TlTypeRef): String = when (t) {
        TlTypeRef.Nat -> "#"
        is TlTypeRef.Bang -> "!${t.param}"
        is TlTypeRef.Named -> buildString {
            if (t.bare && t.name.first().isUpperCase()) append('%')
            append(t.name)
            if (t.args.isNotEmpty()) append('<').append(typeText(t.args.single())).append('>')
        }
    }

    private fun StringBuilder.serializeBody(c: TlCombinator, fs: List<Field>, indent: String) {
        val flagFields = fs.filter { it.isFlags }
        for (ff in flagFields) {
            val local = flagsLocal(ff.param.name)
            append("${indent}var $local = 0\n")
            for (f in fs.filter { it.param.condition?.flagsField == ff.param.name }) {
                val mask = "(1 shl ${f.param.condition!!.bit})"
                val test = if (f.isTrueFlag) "this.${f.name}" else "this.${f.name} != null"
                append("${indent}if ($test) $local = $local or $mask\n")
            }
        }
        for (f in fs) {
            val cond = f.param.condition
            when {
                f.isFlags -> append("${indent}writer.writeInt(${flagsLocal(f.param.name)})\n")
                f.isTrueFlag -> Unit
                cond != null -> {
                    val local = flagsLocal(cond.flagsField)
                    val message = "\"${f.param.name} is required when ${cond.flagsField}.${cond.bit} is set\""
                    append("${indent}if (($local and (1 shl ${cond.bit})) != 0) {\n")
                    append("$indent    val v = this.${f.name} ?: throw kotlin.IllegalArgumentException($message)\n")
                    append("$indent    ${writeExpr(f.param.type, "v", 0)}\n")
                    append("$indent}\n")
                }
                else -> append("$indent${writeExpr(f.param.type, "this.${f.name}", 0)}\n")
            }
        }
        if (fs.isEmpty()) append("${indent}// no fields\n")
    }

    /** whether the value after param [index] of [c] is always a boxed vector, so a vector field there ends where one starts */
    private fun followedByVector(c: TlCombinator, index: Int): Boolean {
        for (p in c.params.drop(index + 1)) {
            val type = p.type as? TlTypeRef.Named ?: return false
            if (p.condition != null && type.name == "true") continue
            if (type.name != "Vector" || type.bare) return false
            if (p.condition == null) return true
        }
        return false
    }

    private fun StringBuilder.decodeBody(c: TlCombinator, className: String, fs: List<Field>, indent: String) {
        for ((index, f) in fs.withIndex()) {
            val local = flagsLocal(f.param.name)
            val cond = f.param.condition
            val expr = when {
                f.isTrueFlag -> "(${flagsLocal(cond!!.flagsField)} and (1 shl ${cond.bit})) != 0"
                cond != null -> "if ((${flagsLocal(cond.flagsField)} and (1 shl ${cond.bit})) != 0) ${readExpr(f.param.type, followedByVector(c, index))} else null"
                else -> readExpr(f.param.type, followedByVector(c, index))
            }
            append("${indent}val $local = $expr\n")
        }
        val args = fs.filter { !it.isFlags }.joinToString(", ") { "${it.name} = ${flagsLocal(it.param.name)}" }
        append("${indent}return $className($args)\n")
    }

    private fun StringBuilder.equalsHashToString(className: String, typeArgs: String, fs: List<Field>, owner: TlCombinator) {
        val props = fs.filter { !it.isFlags }
        append("\n    /** @suppress */\n    override fun equals(other: kotlin.Any?): kotlin.Boolean {\n")
        append("        if (this === other) return true\n")
        append("        if (other !is $className$typeArgs) return false\n")
        for (f in props) {
            val t = propertyType(f, owner)
            val cmp = when {
                t.startsWith("kotlin.ByteArray") -> "this.${f.name}.contentEquals(other.${f.name})"
                t.startsWith("kotlin.collections.List<kotlin.ByteArray>") ->
                    "$runtimePackage.tlBytesListEquals(this.${f.name}, other.${f.name})"
                else -> "this.${f.name} == other.${f.name}"
            }
            append("        if (!($cmp)) return false\n")
        }
        append("        return true\n    }\n")
        append("\n    /** @suppress */\n    override fun hashCode(): kotlin.Int {\n")
        append("        var h = CONSTRUCTOR_ID\n")
        for (f in props) {
            val t = propertyType(f, owner)
            val hc = when {
                t.startsWith("kotlin.ByteArray") -> "this.${f.name}.contentHashCode()"
                t.startsWith("kotlin.collections.List<kotlin.ByteArray>") -> "$runtimePackage.tlBytesListHashCode(this.${f.name})"
                t.endsWith("?") -> "(this.${f.name}?.hashCode() ?: 0)"
                else -> "this.${f.name}.hashCode()"
            }
            append("        h = 31 * h + $hc\n")
        }
        append("        return h\n    }\n")
        append("\n    /** @suppress */\n    override fun toString(): kotlin.String {\n")
        append("        val sb = kotlin.text.StringBuilder(\"${className}(\")\n")
        props.forEachIndexed { i, f ->
            val sep = if (i == 0) "" else ", "
            val t = propertyType(f, owner)
            val tlName = f.param.name
            val value = when {
                hidden(tlName) || (tlName in hiddenBytesFields && t.startsWith("kotlin.ByteArray")) ||
                    (tlName in hiddenStringFields && t.startsWith("kotlin.String")) -> "$runtimePackage.tlHidden(this.${f.name})"
                tlName in maskedPhones && t.startsWith("kotlin.String") -> "$runtimePackage.tlMaskPhone(this.${f.name})"
                t.startsWith("kotlin.ByteArray") -> "$runtimePackage.tlBytesToString(this.${f.name})"
                t.startsWith("kotlin.collections.List<kotlin.ByteArray>") -> "$runtimePackage.tlBytesListToString(this.${f.name})"
                else -> "this.${f.name}"
            }
            append("        sb.append(\"$sep${f.name.trim('`')}=\").append($value)\n")
        }
        append("        return sb.append(')').toString()\n    }\n")
    }

    // fields whose values never reach toString, and so no log: key material, login codes and hashes, tokens, passwords,
    // file contents, the password hint and email patterns, invite links, invite hashes and urls, access hashes, ips of
    // sessions, message texts, payment credentials, invoice and bot payloads, store receipts and attestation nonces, the keys
    // of cdn files, bot start parameters, url login match codes, the first letters of a word or phrase login code, and what
    // a secret chat message carries besides its text (captions, names, titles, places, thumbnails, file names, audio). by
    // name, in every schema: a name means the same thing everywhere
    private val hiddenFields = setOf(
        "phone_code_hash", "phone_code", "code", "api_hash", "password", "new_password_hash", "current_password_hash",
        "tmp_password", "A", "M1", "srp_B", "secure_random", "salt", "salt1", "salt2", "server_salt", "new_server_salt",
        "nonce", "new_nonce", "server_nonce", "new_nonce_hash", "new_nonce_hash1", "new_nonce_hash2", "new_nonce_hash3",
        "play_integrity_nonce", "dh_prime", "g_a", "g_b", "g_a_hash", "g_a_or_b", "key_fingerprint", "encrypted_data",
        "encrypted_answer", "encrypted_message", "auth_key_id", "perm_auth_key_id", "temp_auth_key_id", "temp_session_id",
        "bytes", "file_reference", "data", "hint", "email_unconfirmed_pattern", "login_email_pattern", "email_pattern",
        "link", "url", "access_hash", "ip", "message", "caption", "file_name", "first_name", "last_name", "title",
        "address", "lat", "long", "venue_id", "thumb", "performer", "waveform", "encryption_key", "encryption_iv",
        "start_param", "codes", "receipt", "invite_hash", "chat_invite_hash", "invite_link", "payload", "bot_payload",
        "digital_credential_payload", "match_code", "match_codes", "beginning",
    )

    // file keys and ivs of secret chat media, hidden only as bytes: the api's `key:string` fields are names
    private val hiddenBytesFields = setOf("key", "iv", "random_bytes")

    // invite and confirmation hashes are strings (`messages.importChatInvite`); the `hash:long` of cached lists is not secret
    private val hiddenStringFields = setOf("hash")

    // slugs (`slug`, `gift_code_slug`, any name ending in it) open gift codes, invoices, chat lists, auctions and business links
    private fun hidden(name: String) =
        name in hiddenFields || name.endsWith("token") || name.endsWith("tokens") || name.endsWith("secret") || name.endsWith("slug")

    private val maskedPhones = setOf("phone", "phone_number")

    private fun StringBuilder.combinatorClass(c: TlCombinator, supertypes: String, resultType: String?) {
        val className = if (c.isFunction) functionClass(c) else constructorClass(c)
        val kind = if (c.isFunction) "method" else "constructor"
        val fs = fields(c)
        val generic = c.typeParams.isNotEmpty()
        val typeArgs = if (generic) "<${c.typeParams.joinToString(", ")}>" else ""
        val starArgs = if (generic) "<${c.typeParams.joinToString(", ") { "*" }}>" else ""
        kdoc(c, kind)
        if (isObjectLike(c)) {
            append("public data object $className : $supertypes, TlDecoder<$className> {\n")
                        append("    /** @suppress */\n    public const val CONSTRUCTOR_ID: kotlin.Int = ${c.id}\n\n")
            append("    /** @suppress */\n    override val constructorId: kotlin.Int get() = CONSTRUCTOR_ID\n\n")
            append("    /** @suppress */\n    override fun serializeBare(writer: TlWriter) {}\n")
            if (resultType != null) {
                append("\n    /** @suppress */\n    override fun decodeResult(reader: TlReader): $resultType = ${resultExpr(c)}\n")
                methodMembers(c)
            }
            val legacy = legacyOf(c)
            if (legacy.isEmpty()) {
                append("\n    /** @suppress */\n    override fun decode(reader: TlReader): $className {\n")
                append("        reader.expectConstructor(CONSTRUCTOR_ID, \"${c.name}\")\n")
                append("        return this\n    }\n")
            } else {
                append("\n    /** @suppress */\n    override fun decode(reader: TlReader): $className = when (val id = reader.readInt()) {\n")
                append("        CONSTRUCTOR_ID, ${legacy.joinToString(", ")} -> this\n")
                append("        else -> throw TlDecodeException.unexpectedConstructor(id, \"${c.name}\")\n    }\n")
            }
            append("\n")
            append("    /** @suppress */\n    public fun decodeBare(@Suppress(\"UNUSED_PARAMETER\") reader: TlReader): $className = this\n")
            append("}\n\n")
            return
        }
        val implemented = fieldInterfacesOf(c)
        val overridden = implemented.map { it.field }.toSet()
        val allSupertypes = (listOf(supertypes) + implemented.map { fieldInterfaceFq(it) }).joinToString(", ")
        append("public class $className$typeArgs(\n")
        for (f in fs.filter { !it.isFlags }) {
            val t = propertyType(f, c)
            val default = when {
                f.isTrueFlag -> " = false"
                f.param.condition != null -> " = null"
                else -> ""
            }
            val modifier = if (f.param.name in overridden) "override" else "public"
            append("    $modifier val ${f.name}: $t$default,\n")
        }
        append(") : $allSupertypes {\n")
        append("    /** @suppress */\n    override val constructorId: kotlin.Int get() = CONSTRUCTOR_ID\n\n")
        append("    /** @suppress */\n    override fun serializeBare(writer: TlWriter) {\n")
        serializeBody(c, fs, "        ")
        append("    }\n")
        if (resultType != null) {
            append("\n    /** @suppress */\n    override fun decodeResult(reader: TlReader): $resultType = ${resultExpr(c)}\n")
            methodMembers(c)
        }
        equalsHashToString(className, starArgs, fs, c)
        if (generic) {
            append("\n")
            append("    /** @suppress */\n    public companion object {\n")
                        append("        public const val CONSTRUCTOR_ID: kotlin.Int = ${c.id}\n")
            append("    }\n")
        } else {
            append("\n")
            append("    /** @suppress */\n    public companion object : TlDecoder<$className> {\n")
                        append("        public const val CONSTRUCTOR_ID: kotlin.Int = ${c.id}\n\n")
            val legacy = legacyOf(c)
            if (legacy.isEmpty()) {
                append("        override fun decode(reader: TlReader): $className {\n")
                append("            reader.expectConstructor(CONSTRUCTOR_ID, \"${c.name}\")\n")
                append("            return decodeBare(reader)\n")
                append("        }\n\n")
            } else {
                // bytes of an earlier layer's form, which this constructor reads exactly
                append("        override fun decode(reader: TlReader): $className = when (val id = reader.readInt()) {\n")
                append("            CONSTRUCTOR_ID, ${legacy.joinToString(", ")} -> decodeBare(reader)\n")
                append("            else -> throw TlDecodeException.unexpectedConstructor(id, \"${c.name}\")\n")
                append("        }\n\n")
            }
            
            append("        public fun decodeBare(reader: TlReader): $className {\n")
            if (!c.isFunction && (c.result as TlTypeRef.Named).name in recursiveTypes) {
                // a recursive type counts its depth, so hostile nesting fails to decode instead of overflowing the stack
                append("            reader.nested {\n")
                decodeBody(c, className, fs, "                ")
                append("            }\n")
            } else {
                decodeBody(c, className, fs, "            ")
            }
            append("        }\n")
            append("    }\n")
        }
        append("}\n\n")
    }

    // ---------------------------------------------------------------- files

    /** generates all files; keys are paths relative to the source root */
    fun generate(): Map<String, String> {
        val files = LinkedHashMap<String, String>()
        fun path(pkg: String, name: String) = pkg.replace('.', '/') + "/" + name + ".kt"

        for ((type, constructors) in constructorsByType) {
            val single = constructors.size == 1
            // a lone constructor is the type's class and lives in its own namespace (layer 236 has
            // `walletStakingPrepared = wallet.StakingPrepared`); a sealed hierarchy must stay in one package
            val pkg = if (single) constructorPackage(constructors.single()) else pkg("types", typeNamespace(type))
            for (c in constructors) {
                require(constructorPackage(c) == pkg) { "constructor ${c.name} is not in the namespace of $type" }
            }
            val sb = StringBuilder()
            sb.header(pkg)
            if (!single) sb.typeInterface(type, constructors)
            val supertype = if (single) "$runtimePackage.TlObject" else typeInterfaceFq(type)
            for (c in constructors) sb.combinatorClass(c, supertype, null)
            val fileName = if (single) constructorClass(constructors.single()) else typeInterface(type)
            files[path(pkg, fileName)] = sb.toString()
        }

        for ((ns, functions) in supportedFunctions.groupBy { it.namespace }) {
            val pkg = pkg("functions", ns)
            val sb = StringBuilder()
            sb.header(pkg)
            for (f in functions) {
                val result = kotlinType(f.result, f)
                sb.combinatorClass(f, "$runtimePackage.TlFunction<$result>", result)
            }
            files[path(pkg, "Functions" + (ns?.let { pascal(it).replaceFirstChar(Char::uppercaseChar) } ?: ""))] = sb.toString()
        }

        schema.layer?.let { layer ->
            files[path(basePackage, "Layer")] = buildString {
                append("// generated from $sourceName by the ktproto tl generator, do not edit\n")
                append("package $basePackage\n\n")
                append("/** schema layer of the generated classes */\n")
                append("public const val LAYER: Int = $layer\n")
            }
        }
        for (fi in fieldInterfaces) {
            val pkg = pkg("types", null)
            val type = "kotlin.collections.List<${boxedFq(fi.elementType)}>"
            files[path(pkg, fi.name)] = buildString {
                append("// generated from $sourceName by the ktproto tl generator, do not edit\n")
                append("package $pkg\n\n")
                append("/** a constructor with a `${fi.field}:Vector<${fi.elementType}>` field */\n")
                append("public interface ${fi.name} {\n")
                append("    /** the `${fi.field}` field */\n")
                append("    public val ${camel(fi.field)}: $type\n")
                append("}\n")
            }
        }
        return files
    }

    private fun StringBuilder.typeInterface(type: String, constructors: List<TlCombinator>) {
        val name = typeInterface(type)
        val recoverable = recoverableTypes[type]
        append("/** tl type `$type`, see ${docLink("type", type)} */\n")
        append("public sealed interface $name : $runtimePackage.TlObject {\n")
        val decoder = if (recoverable != null) "$runtimePackage.TlRecoverableDecoder<$name>" else "TlDecoder<$name>"
        append("    /** @suppress */\n    public companion object : $decoder {\n")
        append("        override fun decode(reader: TlReader): $name = when (val id = reader.readInt()) {\n")
        for (c in constructors) {
            append("            ${constructorFq(c)}.CONSTRUCTOR_ID -> ${constructorFq(c)}.decodeBare(reader)\n")
            for (id in legacyOf(c)) append("            $id -> ${constructorFq(c)}.decodeBare(reader)\n")
        }
        append("            else -> throw TlDecodeException.unexpectedConstructor(id, \"$type\")\n")
        append("        }\n")
        if (recoverable != null) {
            append("\n        override fun isConstructor(id: kotlin.Int): kotlin.Boolean = when (id) {\n")
            val ids = constructors.flatMap { c -> listOf("${constructorFq(c)}.CONSTRUCTOR_ID") + legacyOf(c).map { it.toString() } }
            append("            ${ids.joinToString(", ")} -> true\n")
            append("            else -> false\n")
            append("        }\n\n")
            append("        override fun undecodable(bytes: kotlin.ByteArray, unknownConstructorId: kotlin.Int): $name = Undecodable(bytes, unknownConstructorId)\n")
        }
        append("    }\n")
        if (recoverable != null) undecodableClass(type, name, constructors, recoverable)
        append("}\n\n")
    }

    /** where a field lies in a constructor: an `int` at [offset], or bit [bit] of the flags at [offset] */
    private class FixedField(val offset: Int, val bit: Int?)

    /** the place of field [name] in [c] when only fixed-size fields come before it */
    private fun fixedField(c: TlCombinator, name: String): FixedField? {
        var offset = 4
        val flagOffsets = HashMap<String, Int>()
        for (p in c.params) {
            val type = p.type as? TlTypeRef.Named
            val cond = p.condition
            if (p.name == name) {
                return when {
                    cond == null && type?.name == "int" -> FixedField(offset, null)
                    cond != null && type?.name == "true" -> flagOffsets[cond.flagsField]?.let { FixedField(it, cond.bit) }
                    else -> null
                }
            }
            offset += when {
                cond != null -> if (type?.name == "true") 0 else return null
                p.type == TlTypeRef.Nat -> 4.also { flagOffsets[p.name] = offset }
                else -> when (type?.name) {
                    "int" -> 4
                    "long", "double" -> 8
                    "int128" -> 16
                    "int256" -> 32
                    else -> return null
                }
            }
        }
        return null
    }

    private fun StringBuilder.undecodableClass(type: String, name: String, constructors: List<TlCombinator>, recoverable: RecoverableType) {
        append("\n    /**\n")
        append("     * an element of a `Vector<$type>` that could not be decoded because it holds the constructor\n")
        append("     * [unknownConstructorId], which this schema does not know; [bytes] are its tl form, see\n")
        append("     * [$runtimePackage.TlReader.readRecovering]\n")
        append("     */\n")
        append("    public class Undecodable(public val bytes: kotlin.ByteArray, public val unknownConstructorId: kotlin.Int) : $name {\n")
        append("        override val constructorId: kotlin.Int get() = TlReader(bytes).readInt()\n\n")
        append("        override fun serializeBare(writer: TlWriter) {\n")
        append("            writer.writeRaw(bytes, 4)\n")
        append("        }\n\n")
        append("        override fun serialize(writer: TlWriter) {\n")
        append("            writer.writeRaw(bytes)\n")
        append("        }\n")
        for (field in recoverable.fields) {
            val property = camel(field)
            require(property !in setOf("bytes", "unknownConstructorId", "intAt")) { "field $field of $type clashes with Undecodable" }
            val places = constructors.mapNotNull { c -> fixedField(c, field)?.let { c to it } }
            require(places.isNotEmpty()) { "no constructor of $type has $field at a fixed offset" }
            val flag = places.first().second.bit != null
            require(places.all { (it.second.bit != null) == flag }) { "field $field of $type is an int in one constructor and a flag in another" }
            if (flag) {
                append("\n        /** the `$field` flag where the constructor has its flags at a fixed offset, false otherwise */\n")
                append("        public val $property: kotlin.Boolean get() = when (constructorId) {\n")
                for ((c, place) in places) {
                    append("            ${constructorFq(c)}.CONSTRUCTOR_ID -> ((intAt(${place.offset}) ?: 0) and (1 shl ${place.bit})) != 0\n")
                }
                append("            else -> false\n")
            } else {
                append("\n        /** the `$field` field where the constructor has it at a fixed offset, null otherwise */\n")
                append("        public val $property: kotlin.Int? get() = when (constructorId) {\n")
                for ((c, place) in places) {
                    append("            ${constructorFq(c)}.CONSTRUCTOR_ID -> intAt(${place.offset})\n")
                }
                append("            else -> null\n")
            }
            append("        }\n")
        }
        append("\n        private fun intAt(offset: kotlin.Int): kotlin.Int? = if (bytes.size >= offset + 4) TlReader(bytes, offset).readInt() else null\n")
        append("\n        override fun equals(other: kotlin.Any?): kotlin.Boolean =\n")
        append("            other is Undecodable && other.unknownConstructorId == unknownConstructorId && other.bytes.contentEquals(bytes)\n")
        append("\n        override fun hashCode(): kotlin.Int = 31 * bytes.contentHashCode() + unknownConstructorId\n")
        append("\n        override fun toString(): kotlin.String =\n")
        append("            \"$name.Undecodable(constructor=0x\${constructorId.toUInt().toString(16)}, unknownConstructor=0x\${unknownConstructorId.toUInt().toString(16)}, \${bytes.size} bytes)\"\n")
        append("    }\n")
    }

    // ---------------------------------------------------------------- test samples

    /** cheapest constructor of every type, measured by the number of nested required objects */
    private val minimalConstructorOfType: Map<String, TlCombinator> by lazy {
        val inf = Int.MAX_VALUE / 4
        val cost = HashMap<String, Int>() // constructor name -> cost
        fun refCost(type: TlTypeRef): Int = when (type) {
            is TlTypeRef.Named -> when {
                type.name in primitives || type.name == "Bool" || type.name == "true" -> 0
                type.name == "Vector" || type.name == "vector" -> 0
                type.bare -> cost[bareConstructor(type).name] ?: inf
                else -> constructorsByType.getValue(type.name).minOf { cost[it.name] ?: inf }
            }
            else -> 0
        }
        var changed = true
        while (changed) {
            changed = false
            for (c in supportedConstructors) {
                val value = 1 + c.params.filter { it.condition == null }.sumOf { minOf(refCost(it.type), inf) }
                val bounded = minOf(value, inf)
                if (bounded < (cost[c.name] ?: inf)) {
                    cost[c.name] = bounded
                    changed = true
                }
            }
        }
        constructorsByType.mapValues { (type, list) ->
            val best = list.minBy { cost[it.name] ?: inf }
            require((cost[best.name] ?: inf) < inf) { "type $type has no finite sample" }
            best
        }
    }

    private fun sampleValue(type: TlTypeRef, owner: TlCombinator, full: Boolean, seed: Int): String = when (type) {
        TlTypeRef.Nat -> "$seed"
        is TlTypeRef.Bang -> error("no samples for generic values")
        is TlTypeRef.Named -> when (type.name) {
            "int" -> "$seed"
            "long" -> "${seed}L * 1_000_003L"
            "double" -> "$seed.5"
            "string" -> "\"s$seed\""
            "bytes" -> "kotlin.byteArrayOf(1, 2, ${seed % 100})"
            "int128" -> "kotlin.ByteArray(16) { (it + $seed).toByte() }"
            "int256" -> "kotlin.ByteArray(32) { (it + $seed).toByte() }"
            "Bool" -> "${seed % 2 == 0}"
            "true" -> "$full"
            "Vector", "vector" ->
                if (full) "kotlin.collections.listOf(${sampleValue(type.args.single(), owner, false, seed + 1)})"
                else "kotlin.collections.emptyList()"
            else -> if (type.bare) "sampleMin${supportedConstructors.indexOf(bareConstructor(type))}()"
            else "sampleMin${supportedConstructors.indexOf(minimalConstructorOfType.getValue(type.name))}()"
        }
    }

    private fun sampleConstruct(c: TlCombinator, fq: String, full: Boolean): String {
        if (isObjectLike(c)) return fq
        val args = fields(c).filter { !it.isFlags }.mapIndexed { i, f ->
            val value = if (f.param.condition != null && !full) {
                if (f.isTrueFlag) "false" else "null"
            } else {
                sampleValue(f.param.type, c, full, i + 1)
            }
            "${f.name} = $value"
        }
        return "$fq(${args.joinToString(", ")})"
    }

    /**
     * generates test-only sources with a minimal and a full sample value of every generated constructor and
     * non-generic function, plus the decoder that must read it back
     */
    fun generateSamples(): Map<String, String> {
        val pkg = "$basePackage.samples"
        val files = LinkedHashMap<String, String>()
        fun header() = buildString {
            append("// generated from $sourceName by the ktproto tl generator, do not edit\n")
            append("@file:Suppress(\"unused\", \"RedundantSuppression\")\n\n")
            append("package $pkg\n\n")
        }
        val entries = ArrayList<String>()
        val chunkSize = 150
        supportedConstructors.chunked(chunkSize).forEachIndexed { chunk, list ->
            val sb = StringBuilder(header())
            for (c in list) {
                val i = supportedConstructors.indexOf(c)
                val fq = constructorFq(c)
                sb.append("internal fun sampleMin$i(): $fq = ${sampleConstruct(c, fq, false)}\n\n")
                sb.append("internal fun sampleFull$i(): $fq = ${sampleConstruct(c, fq, true)}\n\n")
                val decoder = boxedFq((c.result as TlTypeRef.Named).name)
                entries += "TlSample(\"${c.name} (min)\", sampleMin$i(), $decoder)"
                if (!isObjectLike(c)) entries += "TlSample(\"${c.name} (full)\", sampleFull$i(), $decoder)"
            }
            files[pkg.replace('.', '/') + "/ConstructorSamples$chunk.kt"] = sb.toString()
        }
        val functions = supportedFunctions.filter { it.typeParams.isEmpty() }
        functions.chunked(chunkSize).forEachIndexed { chunk, list ->
            val sb = StringBuilder(header())
            for (f in list) {
                val i = functions.indexOf(f)
                val fq = functionPackage(f) + "." + functionClass(f)
                sb.append("internal fun functionSampleMin$i(): $fq = ${sampleConstruct(f, fq, false)}\n\n")
                sb.append("internal fun functionSampleFull$i(): $fq = ${sampleConstruct(f, fq, true)}\n\n")
                entries += "TlSample(\"${f.name} (min)\", functionSampleMin$i(), $fq)"
                if (!isObjectLike(f)) entries += "TlSample(\"${f.name} (full)\", functionSampleFull$i(), $fq)"
            }
            files[pkg.replace('.', '/') + "/FunctionSamples$chunk.kt"] = sb.toString()
        }
        val index = StringBuilder(header())
        index.append("/** a sample value together with the decoder that reads its boxed form */\n")
        index.append("internal class TlSample(\n")
        index.append("    val name: String,\n")
        index.append("    val value: cn.ellerotta.ktproto.tl.TlObject,\n")
        index.append("    val decoder: cn.ellerotta.ktproto.tl.TlDecoder<cn.ellerotta.ktproto.tl.TlObject>,\n")
        index.append(")\n\n")
        val chunks = entries.chunked(100)
        chunks.forEachIndexed { i, list ->
            index.append("private fun samples$i(): List<TlSample> = listOf(\n")
            list.forEach { index.append("    $it,\n") }
            index.append(")\n\n")
        }
        index.append("/** every generated sample */\n")
        index.append("internal fun allSamples(): List<TlSample> = ")
        index.append(if (chunks.isEmpty()) "emptyList()" else chunks.indices.joinToString(" + ") { "samples$it()" })
        index.append("\n")
        files[pkg.replace('.', '/') + "/AllSamples.kt"] = index.toString()
        return files
    }

    companion object {
        /** `users`, `chats` and `messages` of api results, read by the client's peer cache */
        val DEFAULT_FIELD_INTERFACES: List<FieldInterface> = listOf(
            FieldInterface("WithUsers", "users", "User"),
            FieldInterface("WithChats", "chats", "Chat"),
            FieldInterface("WithMessages", "messages", "Message"),
        )

        /** messages and updates, so one unknown constructor costs one element instead of a history page or an update batch */
        val DEFAULT_RECOVERABLE_TYPES: List<RecoverableType> = listOf(
            RecoverableType("Message", listOf("id", "out")),
            RecoverableType("Update", emptyList()),
        )
    }
}
