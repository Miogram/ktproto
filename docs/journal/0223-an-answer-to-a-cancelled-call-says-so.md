# 0223. an answer to a cancelled call says so in the log

## what

- `MtProtoSession`: with a logger, a call its caller cancelled after it went out keeps the msg_ids it went out under (its
  current one and those of `resent`, journal 0144) with its name in `cancelled`, the newest 256 (`MAX_CANCELLED`). its answer
  then logs `<- rpc_result for cancelled GetHistory 6b0e…` instead of `<- rpc_result for unknown request 6b0e…`; an id the
  session never knew still logs as unknown. nothing else changes: the answer is acknowledged and dropped as before

## why

a tester on a very bad mobile link (miogram 0.2.8, its protocol log `/tmp/tester2/protocol-log.txt`) sent a screenshot of 14
`<- rpc_result for unknown request` within 5 s followed by `rpc_error 420 FLOOD_WAIT_3 for GetFullChannel`. the first reading
was that answers to calls sent again under new msg_ids after a reconnect were lost. the log says otherwise: each of its 62
unknown ids is the id of a `->` line of the app's own calls (13 `GetAppConfig`, 8 `Search`, 8 `GetFile`, 4 `GetFullChannel`,
the rest of a chat's opening: `GetHistory`, `GetChannels`, `GetParticipants`, ...), none of them was re-sent (no `re-sending`
line names them), and the app's navigation lines show a chat left before their answers came: the app cancelled them (miogram
journal 1207, its request cache sent the same calls again and drove the flood wait). answers to calls sent again under new ids
complete the call since journal 0144 (`aLateAnswerToTheIdACallWentOutUnderFirstCompletesIt`); a call sent again after a
reconnect keeps its msg_id while it is younger than about 250 s (`lostAnswerIsResentAfterReconnect`), as the server keeps the
session across connections and answers that id

the log line is what changes: "unknown request" read like a lost answer of the library, when it was an answer nobody waited
for any more.

not done: `rpc_drop_answer` for a cancelled call (https://core.telegram.org/mtproto/service_messages#cancellation-of-an-rpc-query),
which would spare the link the answers of calls nobody waits for; the app now keeps its shared reads running for the next
caller instead (miogram journal 1207), so fewer calls are cancelled at all

## based on

- https://core.telegram.org/mtproto/service_messages_about_messages
- https://core.telegram.org/mtproto/description#message-identifier-msg-id (a msg_id older than 300 s is refused)
- journal 0144

## verification

`FakeServerSessionTest.anAnswerToACallItsCallerGaveUpIsLoggedAsOneToACancelledCall`: a `help.getNearestDc` answered 1 s late,
its caller cancelled once the fake has it; the log must have `<- rpc_result for cancelled GetNearestDc <id>` and no unknown
request line for it.

on the build pc, from a miogram checkout over this one (`-p ../ktproto`):

```
:ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest'
```

before: `44 tests completed, 1 failed` (the new test: the log had `<- rpc_result for unknown request <id>`). after, with
journal 0228 in the tree: `:ktproto-session:test :ktproto-client:test :ktproto-transport:test --continue`, `BUILD SUCCESSFUL
in 6m 36s`, ktproto-session 98 tests, ktproto-client 313, ktproto-transport 32, 0 failures

## left

nothing
