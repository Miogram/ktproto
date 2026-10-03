# 0039. reconnect at once on a network change

## what

- `MtProtoSession.reconnectNow()`: the connection loop waits its backoff on a conflated wake
  channel, so a call ends the wait at once and the next backoff starts again from
  `reconnectDelayMillis`; a current connection is closed, which makes the loop reconnect without
  waiting. when the call comes while a connection is being opened, that connection is closed
  right after it opens and the loop connects again, because it may run over the network that went
  away. unanswered requests are re-sent by the existing `onConnected` logic (same msg_id while
  fresh, so the server answers from its cache)
- `TelegramClient.reconnectNow()`: the same for every open session of the client (main, download
  and upload sessions of every dc)

## why

after airplane mode or a wifi to mobile switch the session sat in an exponential backoff of up
to 30 s, and a socket of the old network that the os had not closed yet was only noticed by the
ping timeout (75 s). nothing told the session that the network was back

## based on

- https://core.telegram.org/mtproto/service_messages#deferred-connection-closure--ping
- https://core.telegram.org/mtproto/description#message-identifier-msg-id (re-sent requests keep
  their msg_id)

## verification

- `./gradlew :ktproto-session:test --rerun` three times: 36 tests, 0 failed each time;
  `reconnectNowSkipsTheBackoff` (60 s backoff, the call completes within 5 s after
  `reconnectNow`, exactly 2 connect attempts) and `reconnectNowReplacesAHalfDeadConnection`
  (the server never answers on the first connection, the call completes on the second one long
  before the 20 s re-send timer)
- `./gradlew build`: 149 tests, 0 skipped, 0 failed

## left

- a connect that hangs on a dead network (tcp connect timeout 10 s) is not interrupted; its
  result is dropped and the next attempt starts at once
