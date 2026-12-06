# 0252. every call carries initConnection until one is answered

## what

the session wraps every api call in `invokeWithLayer(initConnection(...))` until a call that carried it is answered
without an error, not only the first call of a session, a newly bound key or a layer reset. journal 0247 sent the calls
beside the first in `invokeWithLayer` alone until its answer; that wrapper is gone (`Wrap.LAYER`,
`ConnectionInit.withLayer`). a call answered `400 CONNECTION_LAYER_INVALID` or `400 CONNECTION_NOT_INITED` is sent once
more with a new msg_id, and it and every call after it carry `initConnection` again until one is answered; a second
such answer reaches the caller. the old-layer recovery of journal 0248 (reconnect, init again, the call once more) now
puts `initConnection` on every call of the new connection until the first answer, by the same rule

the fake server answers `CONNECTION_LAYER_INVALID` to a call in `invokeWithLayer` alone while the session has no
`initConnection`; one counts for the session once the payload that carried it was handled, since telegram runs the
messages of a payload in parallel

## why

a tester's log of the app's test build 0.3.0 (ktproto 0.5.1-ebac97c, so 0247 and 0248 in, layer 236) showed a notice
"Telegram error 400: CONNECTION_LAYER_INVALID" over the chats list. the protocol log, foreground at 00:08:42:

```
00:08:42.507  connected (session f79476f33333a827)
00:08:42.550  -> InvokeWithLayer > InitConnection > GetDifference (msg ...cd0, seq 3)
00:08:42.706  -> InvokeWithLayer > GetUsers (seq 5)
00:08:42.707  -> InvokeWithLayer > GetDialogFilters (seq 7)
00:08:42.708  -> InvokeWithLayer > GetTopPeers (seq 9)
00:08:42.708  -> InvokeWithLayer > GetAllStories (seq 11)
00:08:43.002  <- new_session_created (first msg ...ccc)
00:08:43.002  <- rpc_error 400 CONNECTION_LAYER_INVALID for GetTopPeers
00:08:43.003  <- rpc_error 400 CONNECTION_LAYER_INVALID for GetDialogFilters
00:08:43.003  <- rpc_error 400 CONNECTION_LAYER_INVALID for GetUsers
00:08:43.004  <- rpc_error 400 CONNECTION_LAYER_INVALID for GetAllStories
00:08:43.116  <- result Difference
```

the four calls in `invokeWithLayer` alone went out before the call carrying `initConnection` was answered, and telegram,
which had not run it yet, refused each of them. the same happened inside one container: the four download sessions
opened at 00:08:44.426 each sent `InvokeWithLayer > InitConnection > GetFile` and four `InvokeWithLayer > GetFile` in one
`msg_container`, and five of those parts came back `CONNECTION_LAYER_INVALID` (the app's avatars asked for their peers
again); a new temporary key at 00:08:49 did the same to `InvokeWithoutUpdates > RegisterDevice` beside
`InitConnection > InvokeWithoutUpdates > GetConfig`, so the push registration of two accounts failed. the main session,
the download sessions and the cdn's take the same `prepare`, so all were affected

the app's 0.2.9 (ktproto 0.4.7) did not have this error: before 0247 the calls beside the first went bare, which telegram
runs in the layer saved with the key (the old-layer constructors of 0247 and 0248), and its log of 5 december shows
`InvokeWithLayer > InitConnection > GetFile` followed by bare `GetFile` parts and no such error. 0247 brought the error,
ktproto main up to b99a528 has it

### what other clients do

read from the sources (Telegram Android `TMessagesProj/jni/tgnet` `ConnectionsManager.cpp`, `Request.cpp`,
`Datacenter.cpp`; tdlib `td/telegram/net/Session.cpp`, `td/mtproto/AuthData.h`, `AuthKey.h`, `CryptoStorer.h`; Telegram
Desktop `mtproto/session_private.cpp`, `session.cpp`, `details/mtproto_dcenter.cpp`, `mtp_instance.cpp`), master
branches of 6 december 2026:

| | what carries initConnection | when it counts as done | what makes it needed again | `CONNECTION_LAYER_INVALID` / `CONNECTION_NOT_INITED` |
|---|---|---|---|---|
| android (tgnet) | every request (`wrapInLayer`, `needInitRequest`) while the dc's `lastInitVersion` (media: `lastInitMediaVersion`) is not the app's version | the first answer that is no error to a request that carried it (`isInitRequest`), saved with the config | a new temporary key, a new app version (how an update moves users to its layer), the system language, the proxy secret | nothing of its own |
| android (opt-in engine, `SharedConfig.mtprotoRustEngine`) | the engine itself, from a hash of version, layer, language, proxy and more (`engineFillEnvironment`); it is prebuilt, its source is not in the repository | not readable | a changed hash, sent with a `help.getConfig` | not readable |
| tdlib | every query, the header (`invokeWithLayer(initConnection(...))`) put in front by `CryptoStorer` while `need_header()` | the first `rpc_result` that is no error (`on_api_response`), and only once logged in; the header goes on for 3 s more | a new key | `on_connection_not_inited`: the header again, the error made a 500, which resends the query |
| desktop | every request while `!connectionInited()` | the first `rpc_result` that is no error (`notifyConnectionInited`) | a new temporary key, a destroyed key, new options (`prepareReInitConnection`) | `setConnectionNotInited`, the request sent again with the layer |
| ktproto 0.5.1 to b99a528 | the first call; the others in `invokeWithLayer` alone until its answer | the answer to that one call | a new session, key or binding, an old-layer reset | `CONNECTION_NOT_INITED` sent once more, `CONNECTION_LAYER_INVALID` to the caller |
| ktproto now | every call until done | the first answer that is no error to a call that carried it | a new session, key or binding, an old-layer reset, either error | init again, the call sent once more |

all three wrap every request until an answer that is no error, which is what the session does now. ktproto stays more
careful than android about when it is needed: every new session (each process start, each new connection's session)
sends it again, where android keeps the dc's state across restarts. tdlib's 3 s after the first answer and its header
before login are not taken: a call that leaves after the answer arrived goes after `initConnection` ran, and the one
resend with `initConnection` covers a server that still says otherwise

## based on

- https://core.telegram.org/api/invoking#saving-client-info (`initConnection` with the first query of a connection)
- https://core.telegram.org/api/invoking#layers
- https://core.telegram.org/api/invoking#sequential-requests (calls of a session run in parallel)

## verification

failing first, the tests on b99a528 with only the fake server and the tests changed:

```
./gradlew :ktproto-testing:test --tests '*FakeServerBindingTest*' :ktproto-session:test --tests '*TemporaryKeysTest.calls*' --tests '*TemporaryKeysTest.aCallAnswered*' --tests '*FakeServerSessionTest.rpcErrorsBecomeTypedExceptions'
4 tests completed, 2 failed
callsSentBeforeInitConnectionIsAnsweredCarryIt(): cn.ellerotta.ktproto.session.RpcException: 400 CONNECTION_LAYER_INVALID (users.getUsers)
aCallAnsweredConnectionLayerInvalidGoesOnceMoreWithInitConnection(): cn.ellerotta.ktproto.session.RpcException: 400 CONNECTION_LAYER_INVALID (users.getUsers)
```

this change:

```
./gradlew :ktproto-testing:test --tests '*FakeServerBindingTest*' :ktproto-session:test --tests '*TemporaryKeysTest*' --tests '*FakeServerSessionTest*' --tests '*RequestNameTest*'
FakeServerBindingTest 5 tests, 0 failed; FakeServerSessionTest 55, 0; RequestNameTest 5, 0; TemporaryKeysTest 12, 1 failed:
temporaryKeyIsRenewedAheadUnderLoadWithoutLosingCalls(): initConnection once per key ==> expected: <2> but was: <33>
```

the 40 calls of that test answered 200 ms late now carry `initConnection` on the new key until the first is answered;
the test checks that the calls on the new key carry it and the call after an answer does not:

```
./gradlew :ktproto-session:test --tests '*TemporaryKeysTest*' :ktproto-client:test --tests '*OlderLayerTest*' --tests '*TelegramClientTest*' --tests '*DownloadTest*' --tests '*UploadTest*'
TemporaryKeysTest 12 tests, 0 failed; OlderLayerTest 3, 0; TelegramClientTest 42, 0; DownloadTest 52, 0; UploadTest 16, 0
```

## left

- the app's own part, the stories lists' failure as a notice on the chats list, is in the app (its journal 1377)
