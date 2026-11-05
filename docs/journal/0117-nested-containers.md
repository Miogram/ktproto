# 0117. no container in a container, no gzip in gzip

## what

- `MtProtoSession.processBody` knows the wrappers around a message: a `msg_container` inside a
  container and a `gzip_packed` inside `gzip_packed` throw `TlDecodeException` and the message is
  discarded (logged as `cannot decode message ...: msg_container inside a container`). gzip around
  a container and a container around gzip stay allowed, so the deepest legal nesting is
  gzip, container, gzip
- `processMessage` catches every `Throwable` of a message but `CancellationException`: a
  `TlDecodeException` is logged as before, anything else (an error no check foresaw) is logged as
  `discarding message ...: <class>` and closes the connection like a message that fails a check
- `FakeTelegramServer.pushRaw(body, messageId, contentRelated)` sends bytes as they are, for tests
  of messages a client must refuse

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, medium): `processBody` and
`processMessage` called each other for every container and gzip level. 24 bytes make a container
level and a frame may hold 16 mib, so a few hundred kb of nested containers overflowed the stack
of the actor coroutine; `StackOverflowError` is no `TlDecodeException`, so it ended the actor, the
event channel kept growing and every pending call hung. nested gzip cost an inflate of up to 32 mib
per level. sending it needs the auth key (a malicious dc, or whoever holds the key)

## based on

- https://core.telegram.org/mtproto/service_messages#simple-container ("containers may not be
  nested")
- https://core.telegram.org/mtproto/service_messages#packed-object
- https://core.telegram.org/mtproto/security_guidelines

## verification

```
./gradlew :ktproto-core:test :ktproto-api:test --tests '*NestingDepthTest*' --tests '*ApiSchemaTest*' --tests '*UnknownConstructorTest*' :ktproto-session:test --tests '*HostileMessagesTest*' --tests '*FakeServerSessionTest*'
BUILD SUCCESSFUL in 1m 20s
HostileMessagesTest tests=2 failures=0, FakeServerSessionTest 26/0
```

`HostileMessagesTest.deeplyNestedContainersAreDiscarded` pushes 100000 nested containers (2.4 mb)
and two containers in one; only the update in a single container arrives and the session answers
the next call. `gzipInsideGzipIsDiscarded` pushes gzip in gzip (dropped), gzip, gzip around a
container and a container around gzip (all three arrive)

## left

- the decoders of recursive tl types count their depth separately (journal 0118)
