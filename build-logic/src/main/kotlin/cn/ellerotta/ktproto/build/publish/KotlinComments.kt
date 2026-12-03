package cn.ellerotta.ktproto.build.publish

/**
 * removes the comments of a kotlin source, as `scripts/mirror_tool.py strip` does for the public mirror: strings, raw
 * strings, string templates, char literals and backtick names stay as they are, a leading comment that mentions a
 * copyright or licence stays, lines left empty are dropped and blank-line runs collapsed (never inside a string), and the
 * code outside the comments is checked to be unchanged
 */
object KotlinComments {
    /** thrown for a source the lexer cannot read (an unterminated literal or comment) */
    class LexException(message: String) : RuntimeException(message)

    private enum class Kind { CODE, STR, COMMENT }

    private class Segment(val kind: Kind, val text: StringBuilder)

    private const val SENT = '\u0000'
    private val LICENSE = Regex("copyright|licen[cs]e|spdx-license", RegexOption.IGNORE_CASE)
    private val REGION = Regex("//[ \\t]*#(?:region|endregion)\\b[^\\n]*")
    private const val OPS = "+-*/%<>=!&|^~?:."

    /** [text] without its comments; the same string when it has none */
    fun strip(text: String): String {
        val segments = Lexer(text).run()
        if (segments.joinToString("") { it.text } != text) throw LexException("the lexer lost text")
        if (segments.none { it.kind == Kind.COMMENT }) return text
        val header = mutableListOf<Int>()
        for ((index, segment) in segments.withIndex()) {
            if (segment.kind == Kind.COMMENT) header += index else if (segment.text.isNotBlank()) break
        }
        val keep = if (header.any { LICENSE.containsMatchIn(segments[it].text) }) header.toSet() else emptySet()
        val pieces = StringBuilder()
        val protectedNewlines = HashSet<Int>()
        var tail = ""
        for ((index, segment) in segments.withIndex()) {
            var t = segment.text.toString()
            val after = segments.getOrNull(index + 1)?.text?.toString() ?: ""
            val marker = segment.kind == Kind.COMMENT && REGION.matches(t) && tail.isBlank() &&
                (after.isEmpty() || after.startsWith("\n"))
            if (segment.kind == Kind.COMMENT && index !in keep && !marker) {
                t = if ('\n' in t) {
                    val codeBefore = tail.isNotBlank()
                    val codeAfter = after.substringBefore('\n').isNotBlank()
                    if (codeBefore && codeAfter) "$SENT\n$SENT" else "$SENT"
                } else {
                    "$SENT"
                }
            } else if (segment.kind == Kind.STR) {
                t.forEachIndexed { i, c -> if (c == '\n') protectedNewlines += pieces.length + i }
            }
            pieces.append(t)
            tail = if ('\n' in t) t.substringAfterLast('\n') else tail + t
        }
        val lines = mutableListOf<Pair<String, Boolean>>()
        var position = 0
        var inString = false
        for (line in pieces.split('\n')) {
            lines += line to inString
            val end = position + line.length
            inString = end in protectedNewlines
            position = end + 1
        }
        val trailingNewline = text.endsWith("\n")
        if (trailingNewline && lines.isNotEmpty() && lines.last().first.isEmpty()) lines.removeAt(lines.lastIndex)
        val out = mutableListOf<Pair<String, Boolean>>()
        for ((raw, protected) in lines) {
            var line = raw
            if (SENT in line) {
                val parts = line.split(SENT)
                var joined = parts[0]
                for (part in parts.drop(1)) joined = joinAt(joined, part)
                if (joined.isBlank()) continue
                line = joined
            }
            val blank = !protected && line.isBlank()
            if (blank && (out.isEmpty() || out.last().second)) continue
            out += line to blank
        }
        while (out.isNotEmpty() && out.last().second) out.removeAt(out.lastIndex)
        val result = out.joinToString("\n") { it.first } + if (trailingNewline) "\n" else ""
        if (SENT in result) throw LexException("a removed comment left a mark")
        if (codeTokens(result) != codeTokens(text)) throw LexException("stripping the comments changed the code")
        return result
    }

    private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$' || c == '@'

    private fun joinAt(left: String, right: String): String {
        val l = left.trimEnd(' ', '\t')
        val r = right.trimStart(' ', '\t')
        if (l.isBlank()) return left + r
        if (r.isEmpty()) return l
        val spaced = l != left || r != right
        val a = l.last()
        val b = r.first()
        val need = spaced || (isWord(a) && isWord(b)) || (a in OPS && b in OPS)
        return l + (if (need) " " else "") + r
    }

    private fun codeTokens(text: String): List<String> {
        val tokens = mutableListOf<String>()
        var code = StringBuilder()
        for (segment in Lexer(text).run()) {
            when (segment.kind) {
                Kind.COMMENT -> Unit
                Kind.STR -> {
                    if (code.isNotEmpty()) tokens += "c$code"
                    code = StringBuilder()
                    tokens += "s${segment.text}"
                }
                Kind.CODE -> segment.text.forEach { if (!it.isWhitespace()) code.append(it) }
            }
        }
        if (code.isNotEmpty()) tokens += "c$code"
        return tokens
    }

    private class Lexer(private val s: String) {
        private val n = s.length
        private var i = 0
        private val out = mutableListOf<Segment>()

        fun run(): List<Segment> {
            kotlin(inTemplate = false)
            return out
        }

        private fun push(kind: Kind, text: String) {
            if (text.isEmpty()) return
            val last = out.lastOrNull()
            if (kind != Kind.COMMENT && last != null && last.kind == kind) last.text.append(text)
            else out += Segment(kind, StringBuilder(text))
        }

        private fun emit(kind: Kind, a: Int, b: Int) {
            if (b > a) push(kind, s.substring(a, b))
        }

        private fun lineEnd(from: Int): Int = s.indexOf('\n', from).let { if (it < 0) n else it }

        private fun blockEnd(from: Int): Int {
            var j = from
            var depth = 0
            while (j < n) {
                when {
                    s.startsWith("/*", j) -> { depth++; j += 2 }
                    s.startsWith("*/", j) -> { depth--; j += 2; if (depth == 0) return j }
                    else -> j++
                }
            }
            throw LexException("unterminated block comment")
        }

        private fun charLiteralEnd(from: Int): Int {
            var j = from + 1
            while (j < n) {
                when (s[j]) {
                    '\\' -> j += 2
                    '\'' -> return j + 1
                    '\n' -> throw LexException("unterminated char literal at $from")
                    else -> j++
                }
            }
            throw LexException("unterminated char literal at $from")
        }

        private fun template(start: Int): Int {
            emit(Kind.STR, start, i)
            emit(Kind.CODE, i, i + 2)
            i += 2
            kotlin(inTemplate = true)
            emit(Kind.CODE, i, i + 1)
            i += 1
            return i
        }

        private fun kotlin(inTemplate: Boolean) {
            var start = i
            var depth = 0
            while (i < n) {
                val c = s[i]
                when {
                    c == '/' && s.startsWith("//", i) -> {
                        emit(Kind.CODE, start, i)
                        val j = lineEnd(i)
                        emit(Kind.COMMENT, i, j)
                        i = j
                        start = j
                    }
                    c == '/' && s.startsWith("/*", i) -> {
                        emit(Kind.CODE, start, i)
                        val j = blockEnd(i)
                        emit(Kind.COMMENT, i, j)
                        i = j
                        start = j
                    }
                    c == '"' -> {
                        emit(Kind.CODE, start, i)
                        if (s.startsWith("\"\"\"", i)) rawString() else string()
                        start = i
                    }
                    c == '\'' -> {
                        emit(Kind.CODE, start, i)
                        val j = charLiteralEnd(i)
                        emit(Kind.STR, i, j)
                        i = j
                        start = j
                    }
                    c == '`' -> {
                        val j = s.indexOf('`', i + 1)
                        if (j < 0 || '\n' in s.substring(i, j)) throw LexException("unterminated backtick name at $i")
                        i = j + 1
                    }
                    c == '{' -> { depth++; i++ }
                    c == '}' -> {
                        if (inTemplate && depth == 0) {
                            emit(Kind.CODE, start, i)
                            return
                        }
                        depth--
                        i++
                    }
                    else -> i++
                }
            }
            if (inTemplate) throw LexException("unterminated string template")
            emit(Kind.CODE, start, n)
        }

        private fun string() {
            var start = i
            i++
            while (i < n) {
                when {
                    s[i] == '\\' -> i += 2
                    s[i] == '"' -> { i++; emit(Kind.STR, start, i); return }
                    s[i] == '\n' -> throw LexException("unterminated string at $start")
                    s.startsWith("\${", i) -> start = template(start)
                    else -> i++
                }
            }
            throw LexException("unterminated string at $start")
        }

        private fun rawString() {
            var start = i
            i += 3
            while (i < n) {
                when {
                    s.startsWith("\"\"\"", i) -> {
                        while (i < n && s[i] == '"') i++
                        emit(Kind.STR, start, i)
                        return
                    }
                    s.startsWith("\${", i) -> start = template(start)
                    else -> i++
                }
            }
            throw LexException("unterminated raw string at $start")
        }
    }
}
