# 0037. re-sends after new_session_created

## what

- `MtProtoSession`: on `new_session_created` the requests older than `first_msg_id` are sent
  again, as before, but not those that were inside a container whose id is `first_msg_id` or
  later. a container gets its id after its messages, so its requests have lower ids than the
  container; when the server names the container as the first message, they were processed
- `FakeServerSessionTest.unknownAuthKeyIsFatal` subscribes to the session events before the
  call (`CoroutineStart.UNDISPATCHED`); the flow has no replay and the event could come first

## why

`scripts/check-all.sh` failed: `concurrentCallsAreBatchedAndAnswered` counted 33 executions of
30 concurrent calls. the fake server reports the container as `first_msg_id`, the client re-sent
the three requests of that container, and the server ran them again. with telegram this would
mean duplicate side effects (a message sent twice) right after a new session. the second test
failed 2 of 5 runs because of its subscription race

## based on

- https://core.telegram.org/mtproto/service_messages#new-session-creation-notification

## verification

- `./gradlew :ktproto-session:test --rerun` six times: 34 tests, no failures (before: 2 of 3 and
  2 of 5 runs failed)
- `scripts/check-all.sh --no-integration`: 163 tests, 1 skipped, coverage 90.5 % lines, tree
  shaking ok
