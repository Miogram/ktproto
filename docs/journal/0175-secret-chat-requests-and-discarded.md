# 0175. secret chats: requests cannot block later ones, discarded chats do not pile up

## what

- a new request of another user pushes out the oldest waiting request of that user past
  `MAX_REQUESTED_PER_USER` (3) and then the oldest of all past `MAX_REQUESTED` (16), instead of
  being dropped while 16 wait. the pushed out ones are forgotten here only: telling the server
  would let every request make this side send a `messages.discardEncryption`
- a request the other side withdraws (`encryptedChatDiscarded` while it is still `Requested`) is
  forgotten after `ChatDiscarded` was emitted: nothing of it is worth keeping
- before a new chat is added, discarded chats the server knows of are trimmed to
  `MAX_DISCARDED` (100), the oldest first; one whose discard the server has not heard of
  (journal 0171) stays until it has
- "oldest" is the order chats came in (`Chat.order`, stored chats by date then id at `start`):
  dates have a second's resolution and ids are random
- forgetting a chat takes its lock and checks its state again, so an accept that finished
  meanwhile keeps its chat; a forgotten record is wiped
- tests: `SecretRequestsTest` (a withdrawn request is forgotten, the newest 16 of 18 users wait,
  one user keeps 3, discarded chats stay at 100); `SecretChatsLimitsTest` keeps only the oversized
  `g_a` part of its old request test (`anOversizedGaIsDropped`), whose other half asserted the
  dropping this changes

## why

review of 18 november 2026, L6 (the earlier review's L13): discarded chats piled up as records and
files, and 16 undecided requests silently blocked every later one, which any user who can send
chat requests could do

## based on

- https://core.telegram.org/api/end-to-end#sending-a-request
- `docs/11-18-sec-review.md` L6

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretRequestsTest aRequestWithdrawnBeforeItWasAcceptedIsForgotten() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
SecretRequestsTest discardedChatsAreKeptUpToTheLimit() :: org.opentest4j.AssertionFailedError: kept 101
SecretRequestsTest oneUserCannotFillTheRequests() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
SecretRequestsTest theNewestRequestsWaitAndTheOldestMakeRoom() :: kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 20000 ms
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretRequestsTest' --tests '*SecretChatsLimitsTest' --tests '*SecretChatsTest' --tests '*FakeSecretPeerTest' --tests '*SecretDiscardTest' --tests '*SecretChatsEdgeTest' --continue
BUILD SUCCESSFUL in 28s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretRequestsTest" tests="4" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsLimitsTest" tests="8" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretDiscardTest" tests="3" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsEdgeTest" tests="5" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.FakeSecretPeerTest" tests="5" skipped="0" failures="0" errors="0"
```

## left

- requests from many accounts can still push a real one out of the 16; the app sees it leave
  `chats` and the requester can ask again
