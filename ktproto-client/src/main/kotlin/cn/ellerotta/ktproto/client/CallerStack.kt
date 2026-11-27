package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.innermost
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.jvm.internal.CoroutineStackFrame
import kotlinx.coroutines.Job

/**
 * this answer to [function] again, made in the calling coroutine. the session's actor completes every call, so the error it
 * made has only the actor's stack (`MtProtoSession.onRpcResult` ← `runActor`) and never the code that called. the copy's
 * stack is the suspended callers first (the client's call, then the functions that called it, as their continuations chain
 * them: by line where the coroutine's debug metadata is kept, by class where a shrinker removed it), then
 * `_COROUTINE._BOUNDARY`, then the thread that resumed the call. only the error path pays for it: a call that succeeds
 * allocates nothing more, and no stack is captured when a call goes out
 */
internal suspend fun RpcException.inCaller(function: TlFunction<*>): RpcException {
    // the continuation of this function: its caller is the client's call, then whoever called the client
    val caller = suspendCoroutineUninterceptedOrReturn<CoroutineStackFrame?> { (it as? CoroutineStackFrame)?.callerFrame }
    val copy = RpcException.of(code, errorMessage, method ?: function.innermost().methodName)
    copy.stackTrace = callerFrames(caller) + BOUNDARY + copy.stackTrace
    return copy
}

// a coroutine (launch, withContext, coroutineScope) is no function of the caller's; its own frame says nothing
private fun callerFrames(top: CoroutineStackFrame?): Array<StackTraceElement> {
    val frames = ArrayList<StackTraceElement>()
    var frame = top
    while (frame != null && frames.size < MAX_CALLER_FRAMES) {
        if (frame !is Job) frames += frame.getStackTraceElement() ?: StackTraceElement(frame.javaClass.name, "invokeSuspend", null, -1)
        frame = frame.callerFrame
    }
    return frames.toTypedArray()
}

private const val MAX_CALLER_FRAMES = 64

// where the suspended callers end and the resuming thread's stack starts, as kotlinx.coroutines' recovered traces mark it
private val BOUNDARY = StackTraceElement("_COROUTINE._BOUNDARY", "_", null, -1)
