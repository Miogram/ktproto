# 0228. a closed client opens no session

## what

- `TelegramClient`: a call on a closed client fails with `SessionClosedException("the client was closed")` and opens no
  session. `sessionFor` refuses before it dials or claims anything, and again under the client's lock where a new session is
  put among the open ones, so a `close` that came while it dialed (and took the open sessions under that lock) leaves none
  behind; the main session's claim (`MainSessions`) is given back as for a dropped key

## why

`close` sets `offline` back to false (calls waiting for a `connect` after a `disconnect` fail then) and cancels the client's
scope, but `sessionFor` looked only at `offline`: a call made on the client after its close dialed, opened a main session on it
and claimed the login's main session in the process (journal 0201). nobody closes that session, so every later client of the
login was refused with `MainSessionTakenException` for as long as the process lived.

found while checking miogram journal 1207, whose shared reads now run past the screens that asked: a read asked again after an
account switch could go out on the client the switch had closed (the app now clears its reads before it closes a client).
the test below shows the library's side: the call on the closed client was answered, over a session opened for it

## based on

- journal 0201 (one main session per login and dc in the process), https://core.telegram.org/api/errors#406-not-acceptable

## verification

`ParallelSessionsTest.aCallOnAClosedClientOpensNoSessionAndLeavesTheLoginToTheNextClient`, against `FakeCluster`: a client
logged in and closed; a call on it must fail with `SessionClosedException("the client was closed")` without a new connection,
and a second client of the login must get its answer.

on the build pc (`-p ../ktproto :ktproto-session:test :ktproto-client:test :ktproto-transport:test --continue`): before, 313
client tests, 1 failed (the new test: `Expected an exception of class ...SessionClosedException to be thrown, but was
completed successfully with the result: <[User(self=true, ...`, the closed client answered over a new session); after,
`BUILD SUCCESSFUL in 6m 36s`, ktproto-session 98, ktproto-client 313, ktproto-transport 32, 0 failures. miogram's
`AccountsFlowTest` (8) over this tree on the build pc: 0 failures (`BUILD SUCCESSFUL in 3m 29s`)

## left

nothing
