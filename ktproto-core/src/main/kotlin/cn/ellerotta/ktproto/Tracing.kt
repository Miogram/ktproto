package cn.ellerotta.ktproto

/** receives the library's trace sections (decryption, decoding, updates), e.g. into android's `Trace.beginSection` */
public interface Tracer {
    /** a section [name] begins on this thread; sections nest and end on the thread they began on */
    public fun begin(name: String)

    /** the section begun last on this thread ends */
    public fun end()
}

/** where the library's trace sections go: nowhere by default, then a section costs one read of [tracer] */
public object Tracing {
    /** the app's [Tracer], null for none */
    @Volatile
    public var tracer: Tracer? = null
}

/** [block] inside the section [name] of [Tracing.tracer]; [block] must not suspend in between */
@InternalKtprotoApi
public inline fun <T> traced(name: String, block: () -> T): T {
    val tracer = Tracing.tracer ?: return block()
    tracer.begin(name)
    try {
        return block()
    } finally {
        tracer.end()
    }
}
