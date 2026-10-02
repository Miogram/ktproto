package cn.ellerotta.ktproto

/**
 * marks declarations that are public only so that other ktproto modules can use them (crypto primitives,
 * transport framing, session internals)
 */
@RequiresOptIn(
    message = "This is an internal ktproto API shared between modules; it may change without notice.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
public annotation class InternalKtprotoApi
