# 0241. the updates a payment carries

## what

- `carriedUpdates` (`UpdatesManager.kt`): the `Updates` inside a result that wraps one, `messages.chatInviteJoinResultOk`
  (as before), `messages.invitedUsers` and `payments.paymentResult`
- `UpdatesManager`'s result listener hands those updates on like any `Updates` answer: their pts, qts and seq are checked
  and their messages delivered; `PeerCache` learns their users and chats the same way. the join's own branches in both
  are gone, `carriedUpdates` is the one place
- `UpdatesManagerTest.theUpdatesOfAPaymentGoOnAndMoveTheCommonBox`: a `payments.sendStarsForm` answered with a
  `payments.paymentResult` whose updates hold the next common pts event must deliver its message at once and leave no gap
  for the next push; `theUpdatesOfAnInviteGoOnAndMoveTheCommonBox` the same for `messages.addChatUser`'s
  `messages.invitedUsers`

## why

miogram pays a bot's invoice with stars (miogram journal 1291). `payments.sendStarsForm` and `payments.sendPaymentForm`
answer `payments.paymentResult{updates}`, which carries the paid service message, the invoice's edit with its
`receipt_msg_id` and the pts they move. the listener only unwrapped a join's result, so these updates were dropped: the
chat learned of the payment only when the next push found the gap and `updates.getDifference` filled it. the schema's
other wrapper of `Updates`, `messages.invitedUsers` (adding members, creating a group), was dropped the same way

## based on

- https://core.telegram.org/api/updates (results that carry updates), https://core.telegram.org/api/payments,
  https://core.telegram.org/method/payments.sendStarsForm, https://core.telegram.org/constructor/messages.invitedUsers
- journal 0219 (an answer's updates go on as it is received)

## verification

on the build pc, through miogram's runner, from 84bd345

red, the new tests without the fix:

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.UpdatesManagerTest.theUpdatesOf*'
UpdatesManagerTest > theUpdatesOfAPaymentGoOnAndMoveTheCommonBox() FAILED
    kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 10000 ms
UpdatesManagerTest > theUpdatesOfAnInviteGoOnAndMoveTheCommonBox() FAILED
3 tests completed, 2 failed
```

green, with the fix:

```
./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 10m 24s
ktproto-client 331 tests, none failed or skipped; the two new tests 1.2 s each
```

## left

nothing
