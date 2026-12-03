# 0237. a closed client does not connect

## what

- `TelegramClient.connect()` on a closed client throws `SessionClosedException("the client was closed")` before it
  touches anything: `offline`, the state, the stored session, the dcs and the main session claims stay as the close left
  them
- `Closed` is for good: every state change other than the close's goes through `moveTo`, a compare and set that leaves a
  closed client closed. a connect that passed its check as a close began, a `disconnect()` that ends after a close and
  the home session's state collector (which may take a state as the close cancels it) no longer put a closed
  client back into `Connecting`, `Ready` or `Disconnected`, which the closed checks in `invokeOn` and `sessionFor` would
  then miss
- `ParallelSessionsTest.aConnectOnAClosedClientOpensNothingAndLeavesTheLoginToTheNextClient`: a client logged in, taken
  offline (`disconnect()`) and closed, as an app closes an offline account; a `connect()` on it must fail with the closed
  message, leave the state `Closed` and open no connection, and a second client of the login must get its answer, which
  a main session left claimed by the closed client would refuse (`MainSessionTakenException`)

## why

journal 0236 found it in the code: `connect()` set the state to `Connecting` before anything else, and the closed check
of `sessionFor` (journal 0228) looks at the state, so a connect after a close opened a main session on the closed
client, claimed the login's main session for the process (journal 0201) and was answered. nothing closes that session:
the client's scope is cancelled and its open sessions were taken by the close. miogram gets there when it closes an
offline account: the close clears the account's shared reads, a read asked again at once calls the holder's client,
and the holder, offline, calls `connect()` on the client it is closing (miogram journal 1207, ktproto journal 0236)

the red run showed it: the connect on the closed client returned a config the fake dc had just made (`help.getConfig`
on a main session opened after the close, every earlier one being closed by then)

## based on

- journal 0228 (a closed client opens no session for a call), journal 0201 (one main session per login and dc in the
  process), https://core.telegram.org/api/errors#406-not-acceptable

## verification

on the build pc, through miogram's runner (`-p ../ktproto`)

red, the test alone on main 4283133:

```
./gradlew -p ../ktproto :ktproto-client:test --tests '*ParallelSessionsTest.aConnectOnAClosedClientOpensNothingAndLeavesTheLoginToTheNextClient'
aConnectOnAClosedClientOpensNothingAndLeavesTheLoginToTheNextClient() FAILED
    AssertionFailedError: Expected an exception of class cn.ellerotta.ktproto.session.SessionClosedException to be thrown,
    but was completed successfully with the result: <Config(... thisDc=2, ...)>
1 test completed, 1 failed
```

green, with the fix:

```
./gradlew -p ../ktproto :ktproto-client:test
BUILD SUCCESSFUL in 10m 8s
ktproto-client 329 tests, none failed or skipped; the new test 0.4 s
```

## left

nothing
