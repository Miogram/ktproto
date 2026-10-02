package cn.ellerotta.ktproto.build.tl

/** a parsed TL schema */
data class TlSchema(
    val layer: Int?,
    val constructors: List<TlCombinator>,
    val functions: List<TlCombinator>,
)

/** one TL combinator line: a constructor or a function */
data class TlCombinator(
    val name: String,
    val id: Int,
    val typeParams: List<String>,
    val params: List<TlParam>,
    val result: TlTypeRef,
    val isFunction: Boolean,
    val line: String,
) {
    val namespace: String? get() = name.substringBeforeLast('.', "").ifEmpty { null }
    val simpleName: String get() = name.substringAfterLast('.')
}

/** a field of a combinator */
data class TlParam(
    val name: String,
    val type: TlTypeRef,
    val condition: TlCondition?,
)

/** `flagsField.bit?` condition of an optional field */
data class TlCondition(val flagsField: String, val bit: Int)

/** a reference to a type in a field or result position */
sealed interface TlTypeRef {
    /** `#`: a 32-bit natural number, used for flags */
    data object Nat : TlTypeRef

    /** `!X`: a value of the generic type parameter X (a serialized function) */
    data class Bang(val param: String) : TlTypeRef

    /**
     * a named type such as `int`, `Vector<long>`, `%Message`, `future_salt`, or `X` (a generic type parameter
     * used as a result)
     */
    data class Named(val name: String, val bare: Boolean, val args: List<TlTypeRef>) : TlTypeRef
}
