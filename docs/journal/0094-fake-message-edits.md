# 0094. edited messages in the fake update box

## what

- `FakeUpdates.editMessage(message, users, push)`: the next common pts event is
  `updateEditMessage` with the edited message, kept for `updates.getDifference` (among the other
  updates, like deletions) and pushed in an `updates` container (seq 0) with the given users
- `FakeUpdatesTest.differenceCoversWhatWasNotPushed` edits the second message and finds the edit
  after the deletion in the difference, the pts moved by one more

## why

the app shows bot keyboards that bots change by editing their messages (`updateEditMessage`,
https://core.telegram.org/api/bots/buttons). its tests had no way to push an edit the client's
updates manager accepts: an edit needs the next pts of the common box, which only `FakeUpdates`
knows, and a pushed update the box does not record is lost again on the next difference

## verification

```
./gradlew :ktproto-testing:test --max-workers=2
BUILD SUCCESSFUL in 12s
cn.ellerotta.ktproto.testing.FakeServerBindingTest 4 tests, 0 failures, 0 errors
cn.ellerotta.ktproto.testing.FakeServerHandshakeTest 3 tests, 0 failures, 0 errors
cn.ellerotta.ktproto.testing.FakeUpdatesTest 3 tests, 0 failures, 0 errors
```
