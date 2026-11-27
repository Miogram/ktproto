# 0217. telegram's answer names the call and its caller

## what

- `RpcException.method`: the schema name of the call the `rpc_error` answered (`channels.getFullChannel`), null when
  unknown; the message has it in brackets: `400 CHANNEL_PRIVATE (channels.getFullChannel)`. `MigrateException` and
  `FloodWaitException` take it too, `RpcException.of(code, message, method)` passes it on
- `MtProtoSession.onRpcResult` sets it from the pending request: the function as the caller made it, before the
  session's own `initConnection` wrapper, and unwrapped through any wrapper of the caller's (`invokeWithLayer`,
  `invokeWithoutUpdates`, `invokeAfterMsg`, …): `TlFunction.innermost()`. a request without a function (the binding of a
  temporary key, a ping, `get_future_salts`) is named by its description
- core and the generator: `TlFunction.methodName` (generated as the combinator's name, a class name for a hand written
  function) and `TlFunction.wrappedQuery` (generated for every function whose result is its `query:!X`: the wrappers);
  both are reserved member names now. a constant per class, nothing allocated
- `TelegramClient.invokeOn` (under `invoke`, `invokeOn(dc)` and the file calls) throws telegram's answer as a copy made in
  the calling coroutine (`inCaller`, `CallerStack.kt`): the copy's stack is the suspended callers first, taken from the
  continuation chain (`CoroutineStackFrame.callerFrame`: the client's call, then the functions that called it, by file
  and line where the coroutine debug metadata is there, else by the continuation's class, which r8's mapping retraces;
  coroutines themselves left out), then `_COROUTINE._BOUNDARY` as kotlinx.coroutines marks recovered traces, then the
  thread that resumed the call. the copy keeps the type (`RpcException.of`), and a flood wait the client's own gate
  answers (`FloodGate`, made without a call) is named by the call it held
- tests: `MessageIdsTest.rpcErrorsAreClassified` (the message and the subclasses with a method),
  `FakeServerSessionTest.rpcErrorsBecomeTypedExceptions` (a session's error names `help.getNearestDc` and
  `help.getPremiumPromo`, `invokeWithLayer(invokeWithoutUpdates(help.getNearestDc))` names the inner call),
  `TelegramClientTest.telegramsAnswerNamesTheCallAndCarriesTheCallersStack` (a caller's suspend function is in the
  stack between the client's call and the boundary, no frame of `MtProtoSession`, a gate's flood wait named),
  `KotlinGeneratorTest.functionsKnowTheirSchemaNameAndWrappersTheirQuery`

## why

miogram's tester crash bot sent `400 CHANNEL_PRIVATE` from build 1185 (pixel 7, breadcrumbs chats > chat) whose
retraced stack is only the session actor: `RpcException.of` ← `MtProtoSession.onRpcResult` ← `processBody` ← … ←
`runActor`. the actor completes every call's deferred, so the exception it made has the actor's stack, never the call's
or its caller's: every report of telegram's answer looked the same, and miogram's status page had "CHANNEL_PRIVATE crash:
exact call unknown" for days (miogram journals 0927, 0962, 1078)

a stack captured at every call would name the caller as well, but it costs a `Throwable` (its whole stack walk) per call
on the hot path; the copy is made only when a call failed, where the caller's continuation chain already holds the
callers: the coroutine's own trace recovery (kotlinx.coroutines' debug mode) works the same way, off in release builds

## based on

- the report (`/tmp/channel-private-report.txt`), miogram journals 0927 and 0962
- `kotlin.coroutines.jvm.internal.CoroutineStackFrame`, kotlinx.coroutines' `recoverStackTrace` and its
  `_COROUTINE._BOUNDARY` marker
- https://core.telegram.org/api/invoking (the wrappers), https://core.telegram.org/api/errors

## verification

on the build pc, through the app's included build (2026-11-27): `:ktproto:ktproto-session:test` and
`:ktproto:ktproto-client:test` passed, among them `FakeServerSessionTest` and `MessageIdsTest` with the new method
assertions and `TelegramClientTest.telegramsAnswerNamesTheCallAndCarriesTheCallersStack`; the app's `:data:ktproto` suite
(362 tests) passed but for `StoriesRepositoryTest.aPeerOpenedOutsideTheListsFollowsReadsAndReactions`, which passed alone
right after (a known flaky one). the generator's `KotlinGeneratorTest` lives in build-logic, which the app build does not
run; it was not run. the cost of the copy on a failed call was not measured

## left

- a call that several callers share (miogram's `RequestCache` hands one request's failure to everyone waiting for it)
  carries the stack of the caller that made the request
- without the coroutine debug metadata (r8 may drop `@DebugMetadata`) the callers are their continuations' classes
  without lines; the retraced class still names the function (`ChatViewModel$memberCounts$1`)
- the session's calls outside `TelegramClient` (a bare `MtProtoSession.invoke`) name the call but keep the actor's stack
