# 0091. an updates manager started before the session loads

## what

- `UpdatesManager` reads the logged in user through the new internal
  `TelegramClient.loadedUserId()`, which loads the stored session first if no call did that yet,
  instead of `client.userId`
- regression test `UpdatesManagerTest.aManagerStartedBeforeTheStoredSessionLoadsFollowsTheLogin`:
  a client with a stored login and a manager started before any call, the way an app starts
  them at launch, then `connect()`; the manager catches up what was sent while away and follows
  live updates

## why

on a real account the app had to be refreshed by hand to see new messages. the protocol log
of the phone (prod servers, ktproto 0.2.0-b821ada) showed `updates`, `updateShort` and
`updatesTooLong` arriving, reconnects reported as ready, and not one `updates.getState` or
`updates.getDifference` in the whole log. `client.userId` is null until the first call loads the
stored session, and the app creates the client and starts the manager in one go before
connecting. the manager therefore decided at start that nobody was logged in, deleted the saved
update state and dropped every push; loading a stored session emits no
`AuthorizationChanged`, so it never woke up. the tests always started the manager after
`connect()`, which had loaded the session already

## based on

- https://core.telegram.org/api/updates

## verification

- the new test on the old code: `TimeoutCancellationException` waiting for the message sent
  while away (`UpdatesManagerTest.kt:428`)
- after the fix, `./gradlew :ktproto-client:test --tests '*UpdatesManagerTest*' --rerun` three
  times: 25 tests, 0 failures each run

## left

- `PeerCache` also reads `client.userId`, but only when it learns from results and updates,
  which come after the first call has loaded the session
