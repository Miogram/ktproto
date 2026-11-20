# 0194. updates named in the protocol log

## what

- `UpdatesManager` writes one line per update to the client's `ProtocolLogger`, prefixed `updates:`: where it came from
  (`push`, `result`, `difference`, `ch<id> difference`), its constructor and what it names and moves, never a text:
  `updates: push updateEditChannelMessage ch4392017866 msg 812 pts 9131/1`, `updates: push updateDeleteChannelMessages
  ch4392017866 ids 811 pts 9132/1`, `updates: push updateShortMessage u7 msg 40 pts 120/1`; any other update by its
  constructor and the box and pts it moves (`updates: push updateReadChannelInbox ch… pts …`), an undecodable one as its
  constructor and size, a container's `seq` after the update. short updates outside a sequence (typing, online statuses)
  are left out, they come by the dozen
- what became of them: `updates: ch4392017866 pts 9131/1 already applied at 9132, updateEditChannelMessage … left out`,
  `updates: ch… pts …/1 after a gap at …, waits`, `updates: seq 5..5 already applied at 7, its 3 updates left out`
- each `updates.getChannelDifference` answer: `updates: ch… difference from 9130: empty, pts 9130`, `…: 2 new, 1 other,
  pts 9133` with a line per message (`ch… difference message ch… msg 813`) and per other update, `…: too long, 1 newest`;
  the messages and other updates of `updates.getDifference` likewise (`updates: difference …`)
- the names come from the generated `toString`, which starts with the constructor's class name also after r8 renamed the
  class; the updates that name messages are written by hand with their chat and ids (`UpdatesLog.kt`)
- `FakeUpdates.editChannelMessage` and `deleteChannelMessages`: a channel's or supergroup's edit and deletion as its next
  pts events, pushed, and listed among the other updates of its channel difference

## why

Miogram's owner reported a member's message that another app showed edited a second after it was sent, while Miogram kept
its first text (Miogram journal 0857). his protocol log has `<- object 0x74ae4240 (692 bytes)` for every push: it cannot say
which update a push carried, whether the edit came at all, or whether the manager dropped it as already applied, so the
report could not be tied to a cause. with these lines the next log says it

## based on

- https://core.telegram.org/api/updates (pts, pts_count, seq, gaps, `updates.getChannelDifference`)
- `docs/NOTES.md` on what the protocol log may hold: ids yes, texts no (journals 0119, 0120)

## verification

new `UpdatesManagerTest.theLogNamesEachUpdateWithItsChatIdsAndPtsAndNoText`: a supergroup message, its edit and its
deletion pushed, then the edit pushed again; the log has exactly the four `push` lines with the group, message id and pts,
then `ch300 pts …/1 already applied at …, updateEditChannelMessage ch300 msg … left out`, and no line holds the message's
text. the first run expected the group's first pts to be 1 and failed (the fake group starts a pts higher); the test takes
the id and pts from the fake now

```
$ ~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*UpdatesManagerTest' :ktproto-testing:test
BUILD SUCCESSFUL in 1m 31s
UpdatesManagerTest tests="38" failures="0" errors="0"
FakeServerBindingTest 4, FakeServerHandshakeTest 3, FakeUpdatesTest 5, 0 failures
```

the app built against it and ran its updates tests (Miogram journal 0857)

## left

- a push the session could not read still shows only as `<- object` and `updates: cannot decode`
