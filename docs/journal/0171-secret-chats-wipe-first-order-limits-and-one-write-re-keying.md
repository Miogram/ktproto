# 0171 - secret chats: wiped before the server hears, ready before the messages, one write per re-keying step

findings L2 to L8 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`), the
rest of L12 and L13 of the review of 10 november 2026

## what

- L2: `discard()` (and so `decline()` and `delete()`) wipes the keys, kept messages and unsent ones
  and stores that first, then tells the server; a failure other than a closed chat no longer throws,
  the server is told again in the background (6 tries, 5 s doubling) while the object runs
- L3: `UpdatesManager` hands the `updateEncryption`s of a difference over before its encrypted
  messages, so a chat accepted while offline is ready when its first messages arrive instead of
  dropping them and acknowledging them
- L4: messages in order that only wait for the app (its `onEvent` failed) are no gap: they count
  against `MAX_UNDELIVERED` (1000, 8 mib) instead of the 32 held after a gap
- L5: the collector of `start(updates)` survives a batch that throws (logged); a message whose tl
  does not encode again (bad utf-8 that grows past the tl limit) is dropped instead of throwing
- L6: at most `MAX_REQUESTED_PER_USER` (2) requests of one user wait to be accepted; past
  `MAX_REQUESTED` (16) the oldest waiting request is declined and forgotten instead of every new
  one being dropped; past `MAX_DISCARDED` (100) discarded chats the oldest are forgotten with their
  files
- L7: a re-keying step is stored in one write: `startRekey` and `requestKey` no longer save before
  the message they queue (which saves), and `acceptKey` queues the commit without a save and stores
  it with the switch to the new key
- L8: `SecretChatCrypto.encrypt` and `decrypt` zero the copy of the chat key that `AuthKey` makes

## why

- offline or on a server error the keys and the kept plaintext of a chat the user closed stayed
  in storage
- telegram's difference lists `updateEncryption` among the other updates, after the encrypted
  messages it makes readable
- an app whose storage failed for a while lost the chat and every undelivered message at the
  33rd one; one exception in a batch ended secret chats until the process restarted
- 16 requests of anyone blocked every later request silently, and closed chats piled up as records
  and files
- a crash between two writes of one re-keying step left the chat on a key the other side had
  dropped, or a re-keying nobody asked for that blocked the next one, with no timeout to recover
- the chat key stayed on the heap once per message

## verification

new tests: `SecretChatsLimitsTest.aDiscardTheServerDoesNotHearWipesTheKeysAllTheSame`,
`anAppThatKeepsFailingIsGivenMoreThanTheGapLimit`, `aBatchThatFailsDoesNotEndTheUpdatesOfSecretChats`
(one storage write fails), `requestsOfOneUserCannotKeepOutEveryoneElse`,
`discardedChatsDoNotPileUp`; `SecretChatsTest.anAcceptanceAndAMessageMissedWhileOfflineBothCome`.
`anOversizedGaAndTooManyWaitingRequestsAreDropped` now checks the limit of one user. the one-write
re-keying and the zeroed key copy have no test of their own: no write is left between the steps,
and the copy cannot be seen from outside; `SecretRekeyTest` passes as before

```
./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 4m 59s
scripts/test-summary.py
ktproto-client (test)                         tests   253  skipped   0  failed   0
./gradlew :ktproto-crypto:test
ktproto-crypto (test)                         tests    44  skipped   0  failed   0
```

## left

a re-keying that hangs for another reason (the other side never answers) still has no timeout:
the record has no time of the step, and adding one is a format change

## the whole review

with this entry all 30 findings of `docs/11-18-sec-review.md` are fixed. the full check after it:

```
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 1m 13s
tree shaking: ok (build/reports/tree-shaking.md)
TOTAL                                         lines  93.7% (5907/6301)  branches  74.0% (3970/5363)
scripts/test-summary.py   (stale integration results of a manual run removed first)
TOTAL                                         tests   535  skipped   0  failed   0
```

the first run failed once in `FakeServerSessionTest.reconnectNowSkipsTheBackoff` (a 5 s timeout
under the load of the whole build); the test passed three times alone and in the second full run
