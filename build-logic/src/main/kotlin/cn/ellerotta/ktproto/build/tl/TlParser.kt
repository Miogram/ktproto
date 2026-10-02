package cn.ellerotta.ktproto.build.tl

/** parser for the subset of the TL language used by the Telegram schemas, see https://core.telegram.org/mtproto/TL */
object TlParser {
    private val layerRegex = Regex("""^//\s*LAYER\s+(\d+)""")
    private val combinatorRegex = Regex("""^([A-Za-z_][\w.]*)(?:#([0-9a-fA-F]{1,8}))?\s*(.*?)\s*=\s*(.+?)\s*;$""")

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
        val id = idHex.toLong(16).toInt()
        val typeParams = ArrayList<String>()
        val params = ArrayList<TlParam>()
        for (token in paramsText.split(' ').filter { it.isNotBlank() }) {
            if (token.startsWith("{")) {
                val inner = token.removePrefix("{").removeSuffix("}")
                val (paramName, paramType) = inner.split(':', limit = 2)
                require(paramType == "Type") { "unsupported type parameter $token" }
                typeParams += paramName
                continue
            }
            val colon = token.indexOf(':')
            require(colon > 0) { "unsupported parameter syntax '$token'" }
            val paramName = token.substring(0, colon)
            var typeText = token.substring(colon + 1)
            var condition: TlCondition? = null
            val question = typeText.indexOf('?')
            if (question >= 0) {
                val cond = typeText.substring(0, question)
                val dot = cond.indexOf('.')
                require(dot > 0) { "bad condition $cond" }
                condition = TlCondition(cond.substring(0, dot), cond.substring(dot + 1).toInt())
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
        if (text.startsWith("!")) return TlTypeRef.Bang(text.substring(1))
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
        val simple = name.substringAfterLast('.')
        if (simple.first().isLowerCase()) bare = true
        return TlTypeRef.Named(name, bare, args)
    }
}
