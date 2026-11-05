# 0133. the session sleeps until its next deadline

## what

- `MtProtoSession` has no 250 ms tick any more. after every batch of events the actor computes
  the earliest time `onTick` or the acks in `flush` have something to do (`nextDeadline`) and
  publishes it in a `StateFlow`; a timer coroutine waits for it with `collectLatest`, so a newer
  deadline replaces the wait, and sends one `Tick`
  - the deadlines, with the same comparisons as `onTick`: the next ping, the dead connection
    check (ping interval plus 10 s without data), the resend of every unacknowledged message,
    the ack delay (only once bound, the only time `flush` sends acks), future salts (a minute
    after the last request, and the moment fewer than two salts are left, `saltsDueAt`), the
    rebinding of a temporary key, its forced renewal, the renewal ahead and the hold limit of a
    key made ahead
  - without a connection nothing is due (`onTick` and `flush` do nothing then): the session
    waits for an event only
  - a tick that returned early (dead connection, forced renewal) and leaves something due looks
    again 250 ms later (`RECHECK_MILLIS`), like the old tick did, rather than waking in a loop
- `Clock.delayUntil(millis)`: what the session waits on. the default delays and delays again if
  the wall clock was set back meanwhile; a test clock overrides it
- tests: `TestClock` in the session tests stands still until moved, wakes waiters when moved
  past their time and counts its reads; `TemporaryKeysTest`, `FakeServerSessionTest` and
  `AuthKeyExchangeIT` use such clocks instead of `Clock { atomic.get() }`, which would not wake
  the session after a jump. new `FakeServerSessionTest.anIdleSessionSleepsUntilItsNextDeadline`:
  after a call the session reads its clock not once in a second of real time (the old tick read
  it every 250 ms), sends no ack before the 1 s ack delay of its clock and then sends it, and
  sends its ping not 1 ms before the 20 s interval but at it

## why

an idle app with an open session woke the cpu four times a second for nothing: acks are due a
second after a message, pings every 20 s, renewals hours apart. now an idle connected session
wakes for its ping (and the ack after the pong), a disconnected one not at all. timers also fire
on time instead of up to 250 ms late

on android `delay` runs on the monotonic clock, which stands still in deep sleep: after a resume
a wait ends when its remaining time has passed, not at once as the next 250 ms tick did. the
deadlines are compared with the wall clock as before, and a network change reconnects at once
(`reconnectNow`)

## based on

- https://core.telegram.org/mtproto/service_messages#ping-messages-ping-pong
- https://core.telegram.org/mtproto/service_messages_about_messages#acknowledgment-of-receipt
- https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts
- https://core.telegram.org/api/pfs

## verification

```
/tmp/gw /Users/ian/miogram/ktproto-battery :ktproto-session:test :integration-tests:compileIntegrationTestKotlin
BUILD SUCCESSFUL in 1m 51s
ktproto-session (test)    tests 70  skipped 0  failed 0
FakeServerSessionTest tests="28" skipped="0" failures="0" errors="0"
TemporaryKeysTest tests="8" skipped="0" failures="0" errors="0"
anIdleSessionSleepsUntilItsNextDeadline() time="1.731"

/tmp/gw /Users/ian/miogram/ktproto-battery build
BUILD SUCCESSFUL in 3m 45s
scripts/test-summary.py
ktproto-android (testDebugUnitTest)   tests   7  skipped 0  failed 0
ktproto-api (test)                    tests  22  skipped 0  failed 0
ktproto-client (test)                 tests 149  skipped 0  failed 0
ktproto-core (test)                   tests  28  skipped 0  failed 0
ktproto-crypto (test)                 tests  27  skipped 0  failed 0
ktproto-mtproto (test)                tests  10  skipped 0  failed 0
ktproto-session (test)                tests  70  skipped 0  failed 0
ktproto-testing (test)                tests  12  skipped 0  failed 0
ktproto-transport (test)              tests  13  skipped 0  failed 0
TOTAL                                 tests 338  skipped 0  failed 0
```

## left

- `AuthKeyExchangeIT.temporaryKeyIsRenewedAheadOnAnotherConnection` compiles with its new clock
  but was not run against the test dcs here
