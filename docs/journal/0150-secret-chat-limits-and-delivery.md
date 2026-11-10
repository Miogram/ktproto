# 0150. secret chats: limits against a hostile other side, a lock per chat, no acknowledgement before the app stored

findings M3, M4, L9, L12 and L13 of the security review of 10 november 2026
(`docs/10-11-sec-audit.md`)

## what

### M3: messages held after a gap had no limit

- wrong: a message ahead of `inSeq` went into `record.held` and the whole record was encoded,
  sealed and written again; only an equal seq was dropped. the other side sends valid messages
  with distinct far-ahead `out_seq_no` and never fills the gap: n messages cost n rewrites of a
  record that grows with n, under the lock of every chat, until memory or disk end, and the
  record is stored, so a restart does not help. a server that loses one message for good does
  the same with honest traffic
- fix: `SecretChats.sequence` aborts the chat when a message is more than `MAX_GAP` (1000)
  ahead, or when it would be the 33rd held message (`MAX_HELD`) or bring the held ones past
  `MAX_HELD_BYTES` (512 kib)
- why: telegram's android app (`SecretChatHelper`, the holes queue) aborts at its 5th held
  message; a gap that a resend has not filled after a few dozen messages will not be filled, and
  a gap larger than what the other side keeps (ktproto keeps 500) cannot be. holding without a
  limit and dropping the oldest held were rejected: the first is the bug, the second loses
  messages silently and keeps the chat in a state where nothing after the gap is ever shown
- test: `SecretChatsLimitsTest.messagesHeldAfterAGapNobodyFillsAbortTheChat` (the peer loses one
  message for good with the new `FakeSecretPeer.skip` and sends 33 more: the chat is discarded on
  both sides, no stored record ever held more than 32, none of them reached the app) and
  `aGapOverTheLimitAbortsTheChatAtOnce` (a gap of 1001)

### M4: resend requests kept this side sending under the lock of all chats

- wrong: a `decryptedMessageActionResend` marked up to 1000 kept messages unsent and sent them at
  once inside `locked {}`, the one mutex of every chat; nothing limited how often a range was
  asked for, the kept messages were never trimmed when the other side's `in_seq_no` stood still,
  and `handle` (the updates manager's collector) waited for all of it. repeating the request
  stalls every secret chat and, once the 1024 slots of the updates buffer fill, the cloud updates
- fix:
  - a lock per chat (`Chat.lock`) instead of one for all; a map lock only adds and removes chats
  - a sender per chat (`Chat.sending`, `schedule`, `deliverAll`): one send at a time in sequence
    order, the record's lock taken only to pick and encrypt the next message and to mark it sent.
    what updates make a chat send (resend answers, the layer notification, re-keying, aborts'
    `discardEncryption`, `receivedQueue`) goes out in the background, so `handle` never waits for
    the network; the app's own sends still wait for their answer
  - a chat answers at most `MAX_RESENDS_PER_MINUTE` (5) requests and `MAX_RESEND` (500) messages
    a minute, and drops a request whose range lies in one answered within that minute (telegram's
    app keeps `requested_holes` for the same reason)
  - at most `MAX_UNCONFIRMED` (500) sent messages or `MAX_UNCONFIRMED_BYTES` (512 kib) are kept;
    past that the oldest sent ones go (unsent ones never)
  - a message is encrypted when it takes its place in the sequence (`Outgoing.encrypted`, not
    stored) and sent with that ciphertext the first time, so a `commitKey` queued before the
    switch to the new key still goes out as the last message under the old one; a retry or
    resend encrypts again with the key in use, as before
- why: sends outside a lock per chat were asked for by the review; one call at a time per chat
  keeps the server's order without `invokeAfterMsgs`. answering every request was rejected (the
  attack), aborting on a repeated request too (telegram's app repeats them for every message
  that arrives after a gap). dropping the oldest confirmed-looking messages instead of aborting
  when the limit is hit keeps a chat with a long-offline peer alive; if the peer later asks for
  one of them the chat aborts, as for any unanswerable resend
- test: `repeatedResendRequestsAreAnsweredOnceWhileOtherChatsGoOn` (the peer, with the new
  `confirms = false`, never confirms 40 messages and asks ten times for all of them while the
  fake server takes 100 ms per send of that chat, new `FakeSecretChats.sendDelayMillis`: the 40
  go out once, and a message of another chat arrives and one goes out within 3 s each; the old
  code spent 40 s under the common lock) and `unconfirmedMessagesAreKeptUpToTheLimit` (520 sent,
  at most 500 stored)

### L9: request() replaced a chat the server named again

- wrong: `records[record.id] = record` without the check the incoming path has: a server
  answering `messages.requestEncryption` with the id of a ready chat replaced its keys without
  `wipe()` and without `ChatDiscarded`
- fix: `request` throws `SecurityCheckException` and wipes the new exponent when the answer names
  a known chat; that chat stays as it was. the map lock is held over `requestEncryption` until the
  new chat is added, so the `updateEncryption` of a quick acceptance finds it
- why: discarding the named id, as the review suggests, would end the existing chat too (the id
  is all `discardEncryption` takes) and gives a lying server nothing it could not do already; the
  dangling request on the server can only become a chat this side ignores
- test: `aServerAnsweringARequestWithAKnownChatIsRefused` (new `FakeSecretChats.requestAnswerChatId`:
  the request throws, the ready chat is unchanged and still carries messages)

### L12: a message was acknowledged before the app could store it

- wrong: `inSeq` was saved and `messages.receivedQueue` sent while the message sat in a
  `SharedFlow` without replay: a process that died in between, or an app not collecting yet, lost
  it for good (the server deleted it, a resend is dropped as repeated)
- fix: `SecretChats(client, storage, onEvent)` takes a suspending sink instead of the `events`
  flow. a received message goes into the chat's record (`held`, also when it is next in order) and
  is stored before `onEvent` sees it; it leaves the record, and `inSeq` moves, only after `onEvent`
  returned. if the process ends first, `start` gives it again; if `onEvent` throws, it stays and
  comes again with the chat's next message. `receivedQueue` comes after the store. the app's
  `SecretStore` passes its `applied` (it stores the row, then returns; a random id it has is
  dropped, so a repeat costs nothing), and throws when it has no account to store into
- why: one delivery path whose return is the acknowledgement keeps the api small. a queue of
  undelivered events in the record plus an explicit `confirm` call was rejected: two paths (the
  live flow and the confirmations) and a call every app must remember; keeping the `SharedFlow`
  next to a sink was rejected for the same reason. `onEvent` runs under its chat's lock, so it
  must not wait for a call on the same chat (Miogram launches its `accept`)
- tests: `aMessageTheAppDidNotStoreComesAgainAfterARestart` (`onEvent` never returns for the
  message, the process restarts over the same storage: it arrives, then the next one) and
  `aMessageTheAppFailedOnComesAgainWithTheNextOne`. `SecretChatsTest.aRestartFromStorageKeepsTheChatWorking`
  now waits until the stored chat holds no message before it restarts: a restart right after
  `onEvent` returned but before the record was written gives that message again, by design

### L13: state that grew with what the server or the other side sent

- wrong: every `encryptedChatRequested` became a record and a file, its `g_a` of any length until
  `accept`; the event queue was `Channel.UNLIMITED`
- fix: a request is dropped when 16 (`MAX_REQUESTED`) wait to be accepted or when its `g_a` is
  over 256 bytes (`MAX_G_A_BYTES`, the size of the 2048-bit `p` it must be below); the event queue
  is gone (L12), events are handed over in order and awaited
- why: dropping costs nothing and an honest user does not get 16 requests that nobody accepts
  (Miogram accepts at once); declining each would let the server make this side send per request.
  the full range check of `g_a` still runs at `accept`, it needs the current `p`
- test: `anOversizedGaAndTooManyWaitingRequestsAreDropped` (new `FakeSecretChats.forgeRequest`: a
  300 byte `g_a` and a 17th request are not chats, an accepted one makes room for the next)

### also

- `SecretChatHarness`: `Side` builds its `SecretChats` with a sink that records the events, and
  `beforeEvent` lets a test fail or block it
- docs: README, ARCHITECTURE (secret chats), PROTOCOL (secret chat rows), NOTES (secret chats,
  security review), TESTING (`SecretChatsLimitsTest`)
- Miogram: `SecretStore.start` passes `applied` as the sink and drops its own collector of
  `events`

the dh prime check call site (`SecretChatDh.checkParams` in `dhConfig`) is unchanged: the
explicit miller-rabin of journal 0148 lives behind it

## based on

- https://core.telegram.org/api/end-to-end/seq_no (order, gaps, resend requests, abort)
- https://core.telegram.org/api/end-to-end#sending-a-request (`g_a`)
- https://core.telegram.org/api/end-to-end/pfs (commit as the last message under the old key)
- telegram android `SecretChatHelper.java` (master): `arr.size() >= 4` aborts on the 5th held
  message of a hole, `resendMessages` skips ranges in `requested_holes` and ranges over 10000

## verification

the old code was not run against the new tests (one gradle queue for five agents); each of
them fails on 0.2.1 by construction: no abort and an unbounded `held` (M3), 400 resends under the
common lock past the 3 s (M4), 520 kept messages (M4), `request` returning the replaced chat
(L9), the requests recorded (L13); the L12 tests need the new sink

`/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :data:ktproto:testDebugUnitTest --tests 'app.miogram.SecretChatsRepositoryTest' :app:testProdDebugUnitTest --tests 'app.miogram.SecretChatFlowTest'`:
`FakeSecretPeerTest` 5, `SecretChatStorageTest` 5, `SecretChatsEdgeTest` 5,
`SecretChatsLimitsTest` 8, `SecretFilesTest` 4, `SecretRekeyTest` 3, all passed;
`SecretChatsTest` 10 with 1 failure (`aRestartFromStorageKeepsTheChatWorking`: expected
`[to the new alice]`, was `[to the old alice]`, the redelivery described under L12; the test
fixed as described); `SecretChatFlowTest` 4 tests, 0 failures; `SecretChatsRepositoryTest` 8
failures, each a 90 s timeout in `TelegramClientHolder.release` at the end of the test

the timeouts came from another change running in the same tree that moment (the home dc
switch of journal 0151, fixed there): a run with a trace in the holder's event collector and in
`SecretStore.applied` (removed again) passed, and the
`:data:ktproto:testDebugUnitTest --tests 'app.miogram.SecretChatsRepositoryTest'` result of
17:32 on the current tree reads 8 tests, 0 failures

after the fix of the restart test, the same tests once more:
`/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'`:
BUILD SUCCESSFUL; `FakeSecretPeerTest` 5, `SecretChatStorageTest` 5, `SecretChatsEdgeTest` 5,
`SecretChatsLimitsTest` 8, `SecretChatsTest` 10, `SecretFilesTest` 4, `SecretRekeyTest` 3 tests,
0 failures

## left

- `UpdatesManager` hands its batches over through a buffered `SharedFlow` and may store the new
  qts before `SecretChats` stored the message; a process that dies in that window still loses it.
  closing it needs the manager to wait for its collectors, outside this change
- Miogram stores the other side's ttl and screenshot notices with fresh random ids, so the rare
  repeat after a crash adds a second service row
