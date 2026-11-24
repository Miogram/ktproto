# 0201. a second client of a login is refused, and clients without updates

## what

- `MainSessions.claim` refuses: while one client of a login has its main session on a dc open, another client's main
  session of the same permanent key and dc throws `MainSessionTakenException` (public, an `IllegalStateException` with
  the `dcId`) out of the call or `connect` that would open it. before, the new client closed the first's session and the
  two took turns. the claim is made before the session is registered or started, so a refused one leaves nothing behind;
  the same client's next session of the dc replaces its own claim as before, and a session that closes releases it
- `ClientConfig.receiveUpdates` (default true). false is a helper client for an account an app does not show:
  - every call of its main sessions goes out in `invokeWithoutUpdates` (`DcSession.call`), so telegram never makes its
    connection the one it sends the login's updates to (file sessions are no update target anyway)
  - a new home connection emits no `UpdatesGap` and sends no `updates.getState` (`resubscribe`, `NewSession`)
  - `UpdatesManager.start` throws on such a client
- `ParallelSessionsTest.twoClientsOfOneLoginNeverHaveTheirMainSessionsOpenAtOnce` (the taking turns) is replaced by
  `aSecondClientOfALoginIsRefusedWhileTheFirstIsOpen`; new `aClientWithoutUpdatesNeverBecomesTheUpdatesTargetNorCatchesUp`
- `TelegramClientTest.theNextStartGoesOnWithTheStoredTemporaryKeyAndConfig` simulated a process that died by leaving its
  first client open next to the second in the same process, which is refused now. it keeps what the storage held, closes
  the first client and puts the storage back as it was, so the second still starts from the running process's storage

## why

the comparison of the update handling with telegram's own apps (owner's report of 24 november 2026, d2, recommendation 2
and section 6). telegram ends a login whose main session talks to its non-media dc over two connections at once
(`406 AUTH_KEY_DUPLICATED`); journal 0199 kept one main session per key and dc in the process by closing the other
client's, which hides a client left open: the two take turns, each reconnect claims the session back, the server may
still see them as parallel, and both run their catch-up. the official clients make a second main session impossible
instead: one network stack per account per process (android `AccountInstance`, tdesktop's single instance), and ios'
extensions are "supplementary": `disableUpdates`, every call in `invokeWithoutUpdates`
(`MTRequestMessageService.m`), no update sink. refusing turns a leak into an error the app sees at once; Miogram now
keeps one client per account (its journal 0972), so a refusal is a bug to fix, not a turn to take

rejected:

- keeping the take-over as a fallback next to the refusal: it is what hid the leak
- `invokeWithoutUpdates` for every client of a login after the first instead of a config: which client is "first"
  changes with each open and close; the app knows which account it shows
- exempting clients without updates from the claim: the fake (and, per the errors page, telegram) counts their calls as
  main session traffic too; `invokeWithoutUpdates` decides where updates go, not whether the connection is parallel

## based on

- https://core.telegram.org/api/errors#406-not-acceptable, https://core.telegram.org/api/updates#subscribing-to-updates,
  https://core.telegram.org/method/invokeWithoutUpdates
- telegram ios `Network.swift` (`disableUpdates = supplementary`), `MTRequestMessageService.m` (the
  `invokeWithoutUpdates` wrap); telegram android `AccountInstance`

## verification

failing first (`MainSessionTakenException` and `ClientConfig.receiveUpdates` added but unused, the take-over as before;
`/tmp/watch-run.sh 60 /tmp/d2-before.log --continue :ktproto:ktproto-client:test --tests '…ParallelSessionsTest'
:app:testProdDebugUnitTest --tests 'app.miogram.AccountClientsTest'`, mac): `3 tests completed, 2 failed` here

- `aSecondClientOfALoginIsRefusedWhileTheFirstIsOpen`: "Expected an exception of class MainSessionTakenException to be
  thrown, but was completed successfully" (the second client took the session over)
- `aClientWithoutUpdatesNeverBecomesTheUpdatesTargetNorCatchesUp`: "telegram would send the helper updates ==> expected:
  <0> but was: <1>"

with the fix, first on the mac (`/tmp/d2-after.log`): `:ktproto:ktproto-client:test` 285 tests, 1 failed,
`TelegramClientTest.theNextStartGoesOnWithTheStoredTemporaryKeyAndConfig` with `MainSessionTakenException` (its first
client left open, see above; the test changed). then on the build pc (`/tmp/watch-run.sh 60 /tmp/d2-after2.log --continue
:ktproto:ktproto-client:test :data:ktproto:testDebugUnitTest :app:testProdDebugUnitTest --tests …`): `BUILD SUCCESSFUL in
12m 24s`; `:ktproto:ktproto-client:test` 285 tests in 38 classes, 0 failures (`ParallelSessionsTest` 3, `TelegramClientTest`
37); Miogram's `:data:ktproto` 336 and its nine app classes 36, 0 failures (its journal 0972). `./gradlew build` and
`scripts/check-all.sh` were not run

## left

- a client an app leaks still holds its claim for the rest of the process: the next client of that login fails with
  `MainSessionTakenException` until the leaked one is closed. that is the point, but an app has to close its clients
- a helper client's results (sends, reads) move pts that no manager follows; the account's manager fetches them with its
  next `updates.getDifference` when the app shows it
