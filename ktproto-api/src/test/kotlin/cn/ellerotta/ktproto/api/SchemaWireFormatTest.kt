package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.tl.TlDecoder
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * the wire format of every constructor and method against `schema/api.tl`, read here on its own: bytes written from
 * the schema line alone, once without optional fields, once for each flag bit with only the fields of that bit and once
 * with all of them, decode with the generated decoder and encode back to the same bytes. a field read in the wrong
 * order, under the wrong flag or bit, or with the wrong type fails, which a round trip through the generated code alone
 * cannot show: its encoder and decoder agree with each other
 */
class SchemaWireFormatTest {
    private class Param(val name: String, val type: String, val flags: String?, val bit: Int)

    private class Combinator(val name: String, val id: Int, val params: List<Param>, val result: String, val function: Boolean)

    private val combinators: List<Combinator> = parse(File("../schema/api.tl").readLines())
    private val constructors = combinators.filter { !it.function }
    private val byName = constructors.associateBy { it.name }
    private val byType = constructors.groupBy { it.result }

    // the constructor of each type with the fewest required objects inside, the one nested values use
    private val cheapest: Map<String, Combinator> = run {
        val inf = Int.MAX_VALUE / 4
        val cost = HashMap<String, Int>()
        fun refCost(type: String): Int = when {
            type in PRIMITIVES || type.startsWith("Vector<") || type.startsWith("vector<") -> 0
            type.startsWith("%") -> cost[byType.getValue(type.removePrefix("%")).single().name] ?: inf
            type.substringAfterLast('.').first().isLowerCase() -> cost[type] ?: inf
            else -> byType[type]?.minOf { cost[it.name] ?: inf } ?: inf
        }
        var changed = true
        while (changed) {
            changed = false
            for (c in constructors) {
                val value = minOf(1 + c.params.filter { it.flags == null }.sumOf { minOf(refCost(it.type), inf) }, inf)
                if (value < (cost[c.name] ?: inf)) {
                    cost[c.name] = value
                    changed = true
                }
            }
        }
        byType.mapValues { (_, list) -> list.minBy { cost[it.name] ?: inf } }
    }

    @Test
    fun everyCombinatorReadsAndWritesTheSchemaLayout() {
        val failures = ArrayList<String>()
        var checked = 0
        for (c in combinators) {
            val decoder = decoderOf(c)
            for ((label, bits) in variants(c)) {
                val w = TlWriter()
                w.writeInt(c.id)
                writeFields(w, c, bits, outer = true)
                val bytes = w.toByteArray()
                val problem = try {
                    val reader = TlReader(bytes)
                    val value = decoder.decode(reader)
                    when {
                        reader.remaining != 0 -> "${reader.remaining} bytes left unread"
                        !value.toByteArray().contentEquals(bytes) -> "encodes back to other bytes"
                        else -> null
                    }
                } catch (e: Exception) {
                    "${e::class.simpleName}: ${e.message}"
                }
                if (problem != null) failures += "${c.name} ($label): $problem"
                checked++
            }
        }
        assertTrue(checked > MIN_CHECKS, "only $checked layouts checked")
        if (failures.isNotEmpty()) fail("${failures.size} layouts differ from the schema:\n" + failures.take(50).joinToString("\n"))
    }

    // none, each flag bit on its own, all
    private fun variants(c: Combinator): List<Pair<String, Set<Pair<String, Int>>>> {
        val bits = c.params.mapNotNull { p -> p.flags?.let { it to p.bit } }.distinct()
        return listOf("no optional fields" to emptySet<Pair<String, Int>>()) +
            bits.map { "${it.first}.${it.second} alone" to setOf(it) } +
            listOf("every optional field" to bits.toSet())
    }

    // the combinator under test gets a value in every field and one element in each vector; nested objects are the
    // cheapest constructor of their type with no optional field and empty vectors
    private fun writeFields(w: TlWriter, c: Combinator, bits: Set<Pair<String, Int>>, outer: Boolean) {
        val flagNames = c.params.mapNotNull { it.flags }.toSet()
        for ((index, p) in c.params.withIndex()) {
            when {
                p.type == "#" && p.name in flagNames -> w.writeInt(bits.filter { it.first == p.name }.fold(0) { acc, b -> acc or (1 shl b.second) })
                p.flags != null && (p.flags to p.bit) !in bits -> Unit
                p.type == "true" -> Unit
                else -> writeValue(w, p.type, index + 1, outer)
            }
        }
    }

    private fun writeValue(w: TlWriter, type: String, seed: Int, outer: Boolean) {
        when (type) {
            "#", "int" -> w.writeInt(seed)
            "long" -> w.writeLong(seed * 1_000_003L)
            "double" -> w.writeDouble(seed + 0.5)
            "string" -> w.writeString("s$seed")
            "bytes" -> w.writeBytes(byteArrayOf(1, 2, seed.toByte()))
            "int128" -> w.writeRaw(ByteArray(16) { (it + seed).toByte() })
            "int256" -> w.writeRaw(ByteArray(32) { (it + seed).toByte() })
            "Bool" -> w.writeBool(seed % 2 == 0)
            else -> when {
                type.startsWith("Vector<") || type.startsWith("vector<") -> {
                    if (type.first() == 'V') w.writeInt(VECTOR)
                    val element = type.substringAfter('<').removeSuffix(">")
                    if (outer) {
                        w.writeInt(1)
                        writeValue(w, element, seed + 1, outer = false)
                    } else {
                        w.writeInt(0)
                    }
                }
                type.startsWith("%") -> writeFields(w, byType.getValue(type.removePrefix("%")).single(), emptySet(), outer = false)
                type.substringAfterLast('.').first().isLowerCase() -> writeFields(w, byName.getValue(type), emptySet(), outer = false)
                else -> {
                    val c = cheapest[type] ?: error("no constructor of $type")
                    w.writeInt(c.id)
                    writeFields(w, c, emptySet(), outer = false)
                }
            }
        }
    }

    // the generated decoder of the combinator's boxed form: its type's interface, or the class of a lone constructor
    // or of a method
    @Suppress("UNCHECKED_CAST")
    private fun decoderOf(c: Combinator): TlDecoder<TlObject> {
        val className = if (c.function || byType.getValue(c.result).size == 1) {
            pkg(if (c.function) "functions" else "types", c.name) + "." + pascal(c.name.substringAfterLast('.'))
        } else {
            pkg("types", c.result) + ".Type" + pascal(c.result.substringAfterLast('.'))
        }
        val cls = Class.forName(className)
        val instance = cls.fields.firstOrNull { it.name == "Companion" || it.name == "INSTANCE" }?.get(null)
            ?: error("no decoder in $className")
        return instance as TlDecoder<TlObject>
    }

    private fun pkg(kind: String, name: String): String =
        listOfNotNull("cn.ellerotta.ktproto.api", kind, name.substringBeforeLast('.', "").ifEmpty { null }).joinToString(".")

    private fun pascal(name: String) = name.split('_').filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

    private companion object {
        const val VECTOR = 0x1cb5c415
        const val MIN_CHECKS = 8000
        val PRIMITIVES = setOf("#", "int", "long", "double", "string", "bytes", "int128", "int256", "Bool", "true")

        // constructors the runtime handles
        val SKIPPED = setOf("boolFalse", "boolTrue", "true", "vector")

        fun parse(lines: List<String>): List<Combinator> {
            val out = ArrayList<Combinator>()
            var function = false
            for (raw in lines) {
                val line = raw.substringBefore("//").trim()
                if (line.isEmpty()) continue
                if (line == "---functions---") { function = true; continue }
                if (line == "---types---") { function = false; continue }
                val head = line.substringBefore(' ')
                val name = head.substringBefore('#')
                if ('#' !in head || name in SKIPPED && !function) continue
                val id = head.substringAfter('#').toLong(16).toInt()
                val body = line.substringAfter(' ', "").substringBeforeLast('=').trim()
                val result = line.substringAfterLast('=').trim().removeSuffix(";").trim()
                // generic methods (`invokeWithLayer` and the like) and results of type Object are left out
                if (body.contains('{') || result == "Object") continue
                val params = body.split(' ').filter { it.isNotBlank() }.map { token ->
                    val pname = token.substringBefore(':')
                    val ptype = token.substringAfter(':')
                    if ('?' in ptype) {
                        val cond = ptype.substringBefore('?')
                        Param(pname, ptype.substringAfter('?'), cond.substringBefore('.'), cond.substringAfter('.').toInt())
                    } else {
                        Param(pname, ptype, null, 0)
                    }
                }
                out += Combinator(name, id, params, result, function)
            }
            return out
        }
    }
}
