# 0163 - secret chats: one resend budget for all chats, a bound on unsent replies, fewer writes

finding M2 of the security review of 18 november 2026 (`docs/11-18-sec-review.md`), the rest of
M4 of the review of 10 november 2026

## what

- resend requests of all chats share one budget: at most `MAX_RESEND_ALL_CHATS` (500) messages a
  minute, on top of the 5 requests and 500 messages a minute of each chat; a request over it is
  dropped and logged like one over the chat's limit
- a reply the other side makes this side send (resend requests, re-keying answers, the layer
  notification, `noop`) while `MAX_UNSENT` (600) messages of the chat wait to be sent aborts the
  chat instead of joining the queue; 600 is the 500 a resend may mark unsent plus room for replies
- `deliverAll` stores the chat's record every `SAVE_EVERY_SENT` (32) sent messages, after the app's
  own message it waits for, when a file was stored, and once at the end (also on a failure or
  cancellation), not after every message. a message sent again after a crash is a duplicate the
  other side drops by its `out_seq_no`; a `RANDOM_ID_DUPLICATE` for it counts as sent

## why

one resend request made a chat send up to 500 messages a minute and rewrite its record (up to
512 kib and more) after each one, and the limit was per chat, so a peer with several chats
multiplied it; a `FLOOD_WAIT` that follows closes `messages.sendEncryptedService` for the whole
account. sent messages were trimmed, unsent ones never, so replies queued while sends lagged grew
the record without bound. dropping a reply instead of aborting was rejected: a reply has its
`out_seq_no` once queued, and one never sent leaves a gap the other side asks for forever

## based on

- https://core.telegram.org/api/end-to-end/seq_no
- https://core.telegram.org/api/end-to-end/pfs

## verification

new tests in `SecretChatsLimitsTest`: `resendsOfAllChatsShareOneBudget` (three chats of 180
unconfirmed messages, the peer asks for all of each: 360 go out again, the third request is
dropped, every chat stays ready), `aResendIsNotStoredOnceForEveryMessage` (a resend of 90 messages
writes the record at most 6 times, and every message is stored as sent at the end) and
`repliesThatCannotGoOutAbortTheChatInsteadOfPilingUp` (alice's sends hang, the peer sends 601 key
requests: the chat is discarded)

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'
BUILD SUCCESSFUL in 1m 57s
scripts/test-summary.py
ktproto-client (test)                         tests    43  skipped   0  failed   0
```

## left

telegram's real flood thresholds for `messages.sendEncrypted*` are not known; the budget is the
one the chat limit already used
