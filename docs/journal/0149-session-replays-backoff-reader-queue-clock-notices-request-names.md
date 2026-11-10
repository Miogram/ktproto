# 0149. session: replays, backoff, the reader's queue, clock notices, request names

findings L4, L5, L6, L8 and the third part of L14 of the security review of 10 november 2026
([10-11-sec-audit.md](../10-11-sec-audit.md)). all in `MtProtoSession.kt`

## what

### L4: a replayed packet counted as a sign of life

- wrong: `onPayload` cleared `notFoundAgainIsFatal` and `probeSentAt` right after the decryption
  and set `lastReceivedAt` before the msg_id window, and `processMessage` acknowledged a repeated
  content-related message again
- attack: someone on the path records one packet of the server, then drops everything the server
  sends and replays the packet every few seconds. it decrypts (same key, same session), so the
  session took it for life: the dead connection check (`lastReceivedAt`, 30 s) and the answer
  timeout of a call (`probeSentAt`, 7 s) never fired, the connection stayed `Connected` and calls
  hung until the user gave up; each replay also made the client send an ack
- fix: that state is touched only for a message of the current session that is inside the window
  and new: `processMessage` returns false for a repeated (or even) msg_id, and only then does
  `onPayload` clear `notFoundAgainIsFatal`, `probeSentAt`, set `lastReceivedAt` and report the
  connection ready. a repeated outer message is not acknowledged again; a repeated message inside
  a new container still is (that is telegram sending it again after an ack got lost, and the new
  container proves the server made it). more than 16 repeated outer messages on one connection
  close it (`MAX_REPEATS`), like a failed check. the bytes of a frame that brought nothing new (a
  repeat, another session, outside the window) do not count as a longer answer arriving behind a
  call's ping either: `probeBytes` moves past them, so the 7 s answer timeout still fires
- why this way: the replay check already existed (`RecentIds`), it was only consulted after the
  liveness state was set. dropping all re-acks was rejected: a message telegram sends again because
  our ack got lost comes inside a new container, and without an ack telegram keeps sending it. a
  message for another session no longer counts either (it used to clear `notFoundAgainIsFatal`):
  the old session's messages arrive only on the old connection, whose frames are ignored anyway
- test: `OnPathAttacksTest.aReplayedPacketIsNoSignOfLifeAndIsNotAcknowledgedAgain`: a pushed
  content-related update is captured by a `PathConnection` (a test connection in the hands of the
  path), the path then drops the server's frames and replays the packet at 10 s and 20 s of the
  test clock: no new ack reaches the server, the update arrives once, and at 32 s the connection is
  replaced with "no data for" in the log; a call then succeeds on the new one.
  `aReplayDoesNotHoldACallPastTheAnswerTimeout`: the same capture, then a call (with its ping)
  while the path replays the packet at 3 s and 6 s: the connection is replaced at 7 s and the call
  answered on the new one

### L5: an unauthenticated frame reset the reconnect backoff

- wrong: the connection loop set `backoff = reconnectDelayMillis` and `worked = true` on every
  frame it read, before anything checked it
- attack: on every connection, right after the (pfs) temporary key exchange, the path sends a junk
  frame and then -404. the junk reset the backoff, so the client reconnected about once a second,
  with a temporary key exchange each time, instead of backing off to 30 s
- fix: the actor writes the connection id into `authenticatedConnection` when a new message within
  the window decrypted on it (the same place as L4). when a connection ends, the loop waits until
  the actor has taken every frame it read (`awaitDrained`, from L6's count), then resets the
  backoff, and reconnects at once after a stable connection, only if that connection is the
  authenticated one
- why this way: the loop does not decrypt, only the actor knows whether a frame was real; a flag
  per connection id needs no lock and no new event. waiting for the queue to drain closes the race
  where a real answer was still queued when the socket closed (the connection would have been taken
  for a failed one). a key exchange that completed was rejected as the proof: a key exchange is not
  a binding, and the check must hold without pfs too
- test: `OnPathAttacksTest.junkAndNotFoundOnEveryConnectionBackOffToTheCap`: pfs session against
  the fake server, the path passes the three plain answers of each temporary key exchange, then
  injects 64 random bytes and -404; 50 ms backoff, 800 ms cap: the last two gaps between
  connections are at least 750 ms (before: 50 ms plus a key exchange)

### L6: nothing slowed the socket reader down for the actor

- wrong: the reader handed every frame to the actor through `Channel.UNLIMITED` with `trySend`
- attack: large valid frames replayed faster than the actor decrypts them (frames up to 16 mib)
  queue without bound until the process runs out of memory
- fix: the reader counts the bytes of the frames it handed over and the actor has not taken yet
  (`queuedBytes`); past 8 mib (`MAX_QUEUED_FRAME_BYTES`) it waits (`admit`) until the actor took
  some, so further frames stay in the socket and tcp slows the sender. one frame always fits. the
  actor counts a frame taken after it handled it, also when the session is closed. with L4 a flood
  of replays also closes the connection after 16
- why this way: the event channel carries the callers' `invoke` as well, which uses `trySend` and
  must not fail when frames pile up, so bounding that channel was rejected; a separate bounded
  channel would need a `select` in the actor. a byte budget instead of a frame count: one frame can
  be 16 mib, a count of frames bounds nothing. 8 mib keeps several 1 mib file parts in flight
- test: `OnPathAttacksTest.aFloodOfFramesWaitsInTheSocketNotInMemory`: no server, the actor held at
  its first frame (the logger waits on the "discarding invalid message" line), 400 frames of 64 kib
  (25 mib) offered: the client reads 128 to 131 of them (8 mib plus the frame in the actor and the
  one waiting), not 400

### L8: a withheld `bad_msg_notification` 16 or 17 set the clock back

- wrong: 16 and 17 are taken outside the 300 s window (journal 0126), and both acted even when
  `bad_msg_id` named nothing waiting for an answer: 16 set the clock from the notice's msg_id, 17
  set it and started a new session
- attack: the path holds back a 16 or 17 (or replays an old one once its ids left the recent ids)
  and delivers it later: the clock jumps back by the time held, every message after it gets
  refused or corrected again, and with 17 the server session is replaced
- fix: a 16 or 17 whose `bad_msg_id` (or the container it names) has no message in `sent` is
  logged and ignored
- why this way: a real 16 or 17 is about a message this session sent and still waits for, and the
  server sends it at once. acks are not tracked, so a 16 or 17 about a lone `msgs_ack` is ignored
  too; the next ping (at most 20 s later) or call carries the correction. other codes are left as
  they were: they are not taken outside the window
- test: `OnPathAttacksTest.aClockNoticeAboutNoMessageWaitingChangesNeitherClockNorSession`: 16 and
  17 with msg_ids 400 s old and a 17 of now, all about an id nothing waits for: three "ignoring"
  lines, the clock offset moves less than 5 s, no new session, one `new_session_created` on the
  server, and a call afterwards succeeds

### L14 part 3: request names from a name prefix

- wrong: `requestName` followed any name starting with `Invoke` into its first `query=`
- attack: `bots.invokeWebViewCustomMethod` is no wrapper, its `params` json is whatever the mini app
  sends; a `query=` in it put the text after it into the default log, which apps let users share
- fix: only the wrapper classes are followed (`REQUEST_WRAPPERS`: `invokeAfterMsg`,
  `invokeAfterMsgs`, `initConnection`, `invokeWithLayer`, `invokeWithoutUpdates`,
  `invokeWithMessagesRange`, `invokeWithTakeout`, `invokeWithBusinessConnection`,
  `invokeWithGooglePlayIntegrity`, `invokeWithApnsSecret`, `invokeWithReCaptcha`, the functions with
  a `query:!X` in `schema/api.tl`), into their `query` field: the last field, found as `(query=` or
  `, query=`
- why this way: `ktproto-session` does not depend on `ktproto-api`, so the classes cannot be matched
  by type; a name set keeps the default log as it was. walking the request's bytes was rejected:
  skipping `initConnection`'s `params` (a `JSONValue`) needs a json decoder in the session
- test: `RequestNameTest.onlyTheKnownWrappersAreFollowed`: `InvokeWebViewCustomMethod` with
  `{"query=private words"}`, as an object and as text (so it holds whatever `toString` hides), is
  named alone, also inside `InvokeWithLayer`; `InvokeWithoutUpdates > GetConfig` is still followed

## why

the security review of 10 november 2026 (journal 0146), items L4, L5, L6, L8, L14

## based on

- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/mtproto/description#message-identifier-msg-id
- https://core.telegram.org/mtproto/service_messages_about_messages (acknowledgments, re-sent
  messages, `bad_msg_notification`)
- https://core.telegram.org/mtproto/mtproto-transports#transport-errors
- https://core.telegram.org/api/invoking (the wrapper functions)

## verification

run from the app's tree, one gradle at a time. first the whole session module (before
`aReplayDoesNotHoldACallPastTheAnswerTimeout` and the `probeBytes` change):

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-session:test
BUILD SUCCESSFUL in 59s
ktproto-session (test)                        tests    87  skipped   0  failed   0
```

then the client module, while other changes of the review were under way in the same tree:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test
216 tests completed, 3 failed
StoredSaltTest > staleStoredSaltIsReplacedAndSaved() FAILED
SecretChatStorageTest > aTamperedRenamedOrForeignFileIsSkipped() FAILED
SecretChatsTest > aRestartFromStorageKeepsTheChatWorking() FAILED
```

the two secret chat failures are in files of other fixes of the review being edited at the time.
after the last change, the session classes and the reconnect and salt tests of the client:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-session:test --tests '*OnPathAttacksTest' --tests '*RequestNameTest' --tests '*FakeServerSessionTest' --tests '*HostileMessagesTest' --tests '*TemporaryKeysTest' --tests '*SessionCloseTest' --tests '*EncryptedMessagesTest' --tests '*MessageIdsTest' :ktproto:ktproto-client:test --tests '*StoredSaltTest' --tests '*ReconnectTimingTest'
OnPathAttacksTest 5, RequestNameTest 5, FakeServerSessionTest 35, HostileMessagesTest 6,
TemporaryKeysTest 8, SessionCloseTest 3, EncryptedMessagesTest 5, MessageIdsTest 11: 0 failures
ReconnectTimingTest 4: 0 failures; StoredSaltTest 6, 1 failed (staleStoredSaltIsReplacedAndSaved:
"the salt learned from bad_server_salt was stored ==> expected: <1> but was: <2>")
```

`staleStoredSaltIsReplacedAndSaved` waits for a stored salt that differs from the old one and has
future salts. `new_session_created` with the new salt already saves that (with the old future
salts) before `bad_server_salt` and `get_future_salts` save the right ones; if the second client
closes before those saves reach the file, the third starts with an old future salt. the saves of
`AtomicFile` (fsync and an atomic rename, a change of the same review) are slower, which widens
that window; nothing in this change touches salts or saves. the test now waits for the last save
(the future salts of `get_future_salts`, journal 0151); rerun:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests '*StoredSaltTest'
BUILD SUCCESSFUL in 19s
StoredSaltTest 6 tests, 0 failures
```

the new tests were not run against the code before the change. by that code:
`aReplayedPacketIsNoSignOfLife…` gets a second ack of the replayed message and keeps the
connection at 32 s; `aReplayDoesNotHoldACall…` keeps the connection past 7 s (the replay clears
the probe); `junkAndNotFound…` sees gaps of 50 ms plus a key exchange; `aFloodOfFrames…` reads all
400 frames; `aClockNotice…` logs no "ignoring" line (the clock moves 400 s back and 17 starts a new
session); `onlyTheKnownWrappers…` names the text `InvokeWebViewCustomMethod > private`. not run:
`./gradlew build`, `scripts/check-all.sh`

## left

- a 16 or 17 about a lone `msgs_ack` is ignored; the clock is corrected by the next ping or call
- the 8 mib of the reader's queue and the 16 repeats per connection are constants, not settings
