package cn.ellerotta.ktproto.tl

/**
 * the base of every generated constructor and method (through the sealed class of a constructor's type, or [TlMethod]):
 * one `toString`, `equals` and `hashCode` for all of them over the fields each class lists in [tlFields]
 */
public abstract class TlCombinator : TlObject {
    /**
     * @suppress
     * the class's shape followed by the values of its fields in schema order. the shape is the class name, then for a
     * class with fields a `(` and the fields' names separated by `,`, a name marked `#` hidden (`tlHidden`) or `+` a
     * phone (`tlMaskPhone`), so `SignIn(+phoneNumber,#phoneCodeHash,#phoneCode,emailVerification`; a fieldless object's
     * shape is its name
     */
    protected abstract fun tlFields(): Array<Any?>

    /** @suppress */
    override fun toString(): String {
        val fields = tlFields()
        val shape = fields[0] as String
        var at = shape.indexOf('(') + 1
        if (at == 0) return shape
        val sb = StringBuilder(shape.length + 16 * fields.size).append(shape, 0, at)
        for (i in 1 until fields.size) {
            val end = shape.indexOf(',', at).let { if (it < 0) shape.length else it }
            val kind = shape[at]
            if (i > 1) sb.append(", ")
            sb.append(shape, if (kind == '#' || kind == '+') at + 1 else at, end).append('=')
            val value = fields[i]
            when {
                kind == '#' -> sb.append(tlHidden(value))
                kind == '+' -> sb.append(tlMaskPhone(value as String?))
                value is Boolean -> sb.append(value)
                value is Int -> sb.append(value)
                value is Long -> sb.append(value)
                value is ByteArray -> sb.append(tlBytesToString(value))
                value.isBytesList() -> sb.append(tlBytesListToString(value as List<*>))
                else -> sb.append(value)
            }
            at = end + 1
        }
        return sb.append(')').toString()
    }

    /**
     * @suppress
     * the constructor number is compared as well as the class: r8 merges classes of one shape (fieldless objects, constructors
     * with the same field types) into one class that tells them apart by a hidden id, so the class alone can't tell them
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || other.javaClass !== javaClass) return false
        if ((other as TlCombinator).constructorId != constructorId) return false
        val a = tlFields()
        val b = other.tlFields()
        for (i in 1 until a.size) if (!tlValueEquals(a[i], b[i])) return false
        return true
    }

    /** @suppress */
    override fun hashCode(): Int {
        val fields = tlFields()
        var h = constructorId
        for (i in 1 until fields.size) h = 31 * h + tlValueHashCode(fields[i])
        return h
    }
}

/** the base of every generated method, a [TlFunction] whose result has kotlin type [R] */
public abstract class TlMethod<out R> : TlCombinator(), TlFunction<R>

// a `Vector<bytes>`: no other vector holds byte arrays, and an empty one prints, compares and hashes like any list
private fun Any?.isBytesList(): Boolean = this is List<*> && firstOrNull() is ByteArray

// a field compares as it is declared: byte arrays and their vectors by content, doubles as numbers (0.0 is -0.0, NaN is
// not itself), anything else by its own equals. the same value (cached booleans and small numbers, shared objects) and
// nulls are told first, and the common kinds without a virtual call
private fun tlValueEquals(a: Any?, b: Any?): Boolean {
    if (a === b) return a !is Double || !a.isNaN()
    if (a == null || b == null) return false
    return when (a) {
        is Boolean -> b is Boolean && a == b
        is Int -> b is Int && a == b
        is Long -> b is Long && a == b
        is String -> b is String && a == b
        is ByteArray -> b is ByteArray && a.contentEquals(b)
        is Double -> b is Double && a == b
        is List<*> -> if (a.isBytesList() || b.isBytesList()) tlBytesListEquals(a, b as List<*>) else a == b
        else -> a == b
    }
}

private fun tlValueHashCode(value: Any?): Int = when (value) {
    null -> 0
    is Boolean -> value.hashCode()
    is Int -> value
    is Long -> value.hashCode()
    is String -> value.hashCode()
    is ByteArray -> value.contentHashCode()
    is List<*> -> if (value.isBytesList()) tlBytesListHashCode(value) else value.hashCode()
    else -> value.hashCode()
}
