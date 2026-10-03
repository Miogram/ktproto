# 0050. container budget for re-sends

## what

- the messages re-sent with their msg_ids (after a reconnect, the 20 s timer or a
  `msg_resend_req`) are put into a container with the same check as new ones: a message is
  added only if the container, headers included, stays within 1 mib and 100 messages; a
  single larger message goes alone
- the budget now counts the 8 byte container header and the 16 bytes of msg_id, seqno and
  length before each message, not only the bodies
- `MtProtoSession.invoke` refuses a serialized request over 1 mib - 4 kib with
  `RequestTooLargeException(size, limit)` before it is queued
- `FakeTelegramServer.largestMessageBytes`: the largest client message body the fake server
  decrypted

## why

the re-send loop checked the size before adding the next message, so with 512 kb upload parts
in flight (`uploadFile` sends 4 in parallel on one session) a reconnect re-sent two of them in
one container of 1,048,692 bytes, over ktproto's own 1 mib budget. a request too large to be
sent would be re-sent after every reconnect, so it fails at once instead

## based on

- https://core.telegram.org/mtproto/service_messages#simple-container (container layout:
  msg_id, seqno and bytes before each message)
- https://core.telegram.org/mtproto/mtproto-transports#transport-errors (429 when container or
  service message limits are reached)
- https://core.telegram.org/api/files (parts of at most 512 kb)

## verification

- before the fix, `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest*'`:
  21 tests, 2 failed: `resentFilePartsStayWithinTheContainerBudget` (`largest message 1048692
  bytes`) and `requestOverTheSizeLimitIsRefused` (`Expected an exception of class
  RequestTooLargeException to be thrown, but was RpcException: 400
  METHOD_NOT_IMPLEMENTED_IN_FAKE_SERVER`, the request was sent)
- after: `./gradlew :ktproto-session:test`: passed
- `./gradlew :ktproto-session:test --tests '*FakeServerSessionTest' --rerun` three times:
  21 tests, 0 failures each time (6.6 s, 6.6 s, 6.5 s)

## left

- telegram publishes no byte limit for one message; 1 mib is ktproto's budget
- the `initConnection` wrapper is added after the size check of the first call of a key, so
  that container may exceed the budget by the size of the wrapper
