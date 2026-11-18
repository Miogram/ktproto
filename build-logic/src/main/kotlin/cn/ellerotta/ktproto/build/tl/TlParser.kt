package cn.ellerotta.ktproto.build.tl

/** parser for the subset of the TL language used by the Telegram schemas, see https://core.telegram.org/mtproto/TL */
object TlParser {
    private val layerRegex = Regex("""^//\s*LAYER\s+(\d+)""")
    private val combinatorRegex = Regex("""^([A-Za-z_][\w.]*)(?:#([0-9a-fA-F]{1,8}))?\s*(.*?)\s*=\s*(.+?)\s*;$""")

    // everything a tl line may hold once its comment is gone; the text ends up in kotlin source and
    // kdoc, so `*/`, quotes, backticks, `$` and anything else that could leave a comment or a string
    // are refused here
    private val codeChars = Regex("""^[A-Za-z0-9_.#:?<>{}!%*\[\] =;-]+$""")
    private val identifier = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
    private val qualified = Regex("""^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)?$""")

    /** parses [text] */
    fun parse(text: String): TlSchema {
        var layer: Int? = null
        var functions = false
        val constructors = ArrayList<TlCombinator>()
        val methods = ArrayList<TlCombinator>()
        for ((index, raw) in text.lineSequence().withIndex()) {
            val line = raw.trim()
            layerRegex.find(line)?.let { layer = it.groupValues[1].toInt() }
            val code = line.substringBefore("//").trim()
            if (code.isEmpty()) continue
            require(codeChars.matches(code)) { "line ${index + 1}: characters outside the tl grammar: $code" }
            when (code) {
                "---functions---" -> { functions = true; continue }
                "---types---" -> { functions = false; continue }
            }
            val combinator = try {
                parseLine(code, functions)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("line ${index + 1}: ${e.message}: $code", e)
            } ?: continue
            if (functions) methods += combinator else constructors += combinator
        }
        return TlSchema(layer, constructors, methods)
    }

    /** parses one combinator line; returns null for built-in pseudo constructors */
    fun parseLine(line: String, isFunction: Boolean): TlCombinator? {
        val match = combinatorRegex.matchEntire(line)
            ?: throw IllegalArgumentException("not a combinator")
        val (name, idHex, paramsText, resultText) = match.destructured
        if (idHex.isEmpty()) return null // int ? = Int; vector ...; message ...
        // vector#1cb5c415 {t:Type} # [ t ] = Vector t; is handled by the runtime
        if (name == "vector") return null
        require(qualified.matches(name)) { "bad combinator name $name" }
        require('*' !in line && '[' !in line && ']' !in line) { "repetitions are only supported in built-in types" }
        val id = idHex.toLong(16).toInt()
        val typeParams = ArrayList<String>()
        val params = ArrayList<TlParam>()
        for (token in paramsText.split(' ').filter { it.isNotBlank() }) {
            if (token.startsWith("{")) {
                val inner = token.removePrefix("{").removeSuffix("}")
                val (paramName, paramType) = inner.split(':', limit = 2)
                require(identifier.matches(paramName)) { "bad type parameter $token" }
                require(paramType == "Type") { "unsupported type parameter $token" }
                typeParams += paramName
                continue
            }
            val colon = token.indexOf(':')
            require(colon > 0) { "unsupported parameter syntax '$token'" }
            val paramName = token.substring(0, colon)
            require(identifier.matches(paramName)) { "bad parameter name '$paramName'" }
            var typeText = token.substring(colon + 1)
            var condition: TlCondition? = null
            val question = typeText.indexOf('?')
            if (question >= 0) {
                val cond = typeText.substring(0, question)
                val dot = cond.indexOf('.')
                require(dot > 0) { "bad condition $cond" }
                val flagsField = cond.substring(0, dot)
                val bit = cond.substring(dot + 1).toIntOrNull()
                require(identifier.matches(flagsField) && bit != null && bit in 0..31) { "bad condition $cond" }
                condition = TlCondition(flagsField, bit)
                typeText = typeText.substring(question + 1)
            }
            params += TlParam(paramName, parseType(typeText), condition)
        }
        return TlCombinator(
            name = name,
            id = id,
            typeParams = typeParams,
            params = params,
            result = parseType(resultText.trim()),
            isFunction = isFunction,
            line = line,
        )
    }

    /** parses a type expression such as `Vector<long>`, `%Message`, `!X` or `#` */
    fun parseType(text: String): TlTypeRef {
        if (text == "#") return TlTypeRef.Nat
        if (text.startsWith("!")) {
            val param = text.substring(1)
            require(identifier.matches(param)) { "bad type $text" }
            return TlTypeRef.Bang(param)
        }
        var t = text
        var bare = false
        if (t.startsWith("%")) {
            bare = true
            t = t.substring(1)
        }
        val lt = t.indexOf('<')
        val name: String
        val args: List<TlTypeRef>
        if (lt >= 0) {
            require(t.endsWith(">")) { "bad generic type $text" }
            name = t.substring(0, lt)
            args = listOf(parseType(t.substring(lt + 1, t.length - 1)))
        } else {
            name = t
            args = emptyList()
        }
        require(qualified.matches(name)) { "bad type $text" }
        val simple = name.substringAfterLast('.')
        if (simple.first().isLowerCase()) bare = true
        return TlTypeRef.Named(name, bare, args)
    }
}
