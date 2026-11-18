# 0176. secret chats: every re-keying step is one write

## what

- `enqueue`, `sendServiceQuietly`, `switchKey` and `endRekey` take `save`: a step that changes the
  re-keying and queues a message stores both in one write
  - `startRekey`: the `REQUESTED` stage with its `requestKey`
  - `requestKey`: the `ACCEPTED` stage with its `acceptKey`, or the end of an own request that
    gave way together with what follows
  - `acceptKey`: the queued `commitKey` with the switch to the new key; a failed check ends the
    re-keying together with the queued `abortKey`
  - `commitKey`: the switch with the `noop` under the new key
- the commit is still encrypted with the old key as it is queued, and the sender can only take
  it after the lock is released, so after the write
- tests: `SecretRekeyWritesTest` checks every stored state of a chat through a re-keying alice
  asks for and one the peer asks for: no stage without its message, no commit queued while its
  re-keying is still open

## why

review of 18 november 2026, L7: a re-keying step was stored in two writes (the stage, then the
message; the commit, then the switch). a crash between them desynced the chat silently: a stage
the other side never heard of blocks every later re-keying, a commit sent without the switch
makes the other side's messages under the new key undecryptable here, and no timeout ends either

## based on

- https://core.telegram.org/api/end-to-end/pfs
- `docs/11-18-sec-review.md` L7

## verification

before the change (the run of all new tests of this slice, journal 0170):

```
SecretRekeyWritesTest eachReKeyingStepIsOneWrite() :: org.opentest4j.AssertionFailedError: expected: <[]> but was: <[stage 1 of -6557579839698333448 stored without its message, commit of -6557579839698333448 queued before the switch, stage 2 of -26378656...
```

after it:

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-client:test --tests '*SecretRekeyWritesTest' --tests '*SecretRekeyTest' --tests '*SecretChatsTest' --tests '*SecretSendingBudgetTest' --tests '*FakeSecretPeerTest' --continue
BUILD SUCCESSFUL in 19s
testsuite name="cn.ellerotta.ktproto.client.secret.SecretRekeyWritesTest" tests="1" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretRekeyTest" tests="3" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretChatsTest" tests="10" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.SecretSendingBudgetTest" tests="3" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.client.secret.FakeSecretPeerTest" tests="5" skipped="0" failures="0" errors="0"
```

## left

- a re-keying the other side never answers still stays open (the pfs page names no timeout);
  this side then answers the other side's requests with `abortKey` until the chat ends
