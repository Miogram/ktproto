# 0144. downloads retry timeouts without end, late answers to re-sent calls are kept

## what

- `downloadFile`: a part that fails with a server error (-503 `Timeout`, 5xx, any code that is no
  client error) or a transport error is asked for again for as long as the flow is collected:
  `retries` defaults to `Int.MAX_VALUE` (was 3). the wait grows by 0.5 s per failure of the part and
  stops at 10 s (`backOff`, `retryDelay` in `Retries.kt`; uploads get the cap too). every
  `FLOOD_WAIT_X` of a part is waited out without counting, also above
  `ClientConfig.floodWaitThresholdSeconds` (`Download.part` catches `FloodWaitException` before
  `RpcException`); `FLOOD_PREMIUM_WAIT_X` stays as it was. `downloadSecretFile` defaults to the
  same
- `MtProtoSession`: a call sent again under a new msg_id (`requeue(sameId = false)`: an id older
  than about 250 s after a reconnect or the resend timer, `bad_server_salt`,
  `bad_msg_notification` 16/17/20/32/33, a new session, a new or rebound temporary key,
  `AUTH_KEY_PERM_EMPTY`, `CONNECTION_NOT_INITED`) keeps its earlier ids in `resent` until it is
  answered or cancelled. an `rpc_result` for an earlier id completes the call (its new copy is
  taken out of `sent`, the outbox and the same-id resends) and logs
  `<- rpc_result for <old>, sent again as <new>` instead of
  `<- rpc_result for unknown request <old>`

## why

the app's device qa (miogram journal 0644, its protocol log): a 21 mb file never finished. at
about 7.3 mb dc 2 answered `rpc_error -503 Timeout for GetFile` to two parts in a row every ~6 s;
the fourth for one part was over `retries = 3`, `downloadFile` threw, its workers were cancelled
and the other part's answer, sent by telegram a moment later, came as `rpc_result for unknown
request` (19:06:13.999 and 19:06:14.491). telegram android never gives up on such errors: tgnet's
`ConnectionsManager` repeats a request answered with 500 or a negative code after
`min(serverFailureCount, 10)` seconds unless it is flagged to fail on server errors, which
`FileLoadOperation`'s `upload.getFile` is not, and it holds `FLOOD_WAIT_X` requests until the wait
is over. a late answer to an id the session gave up is the server's work and is used now instead of
being thrown away

## based on

- https://core.telegram.org/api/errors#other-error-codes (-503 `Timeout`: the request may be
  repeated, the server may still answer)
- https://core.telegram.org/mtproto/service_messages_about_messages
- telegram android `TMessagesProj/jni/tgnet/ConnectionsManager.cpp` (`serverFailureCount`,
  `RequestFlagFailOnServerErrors`, `FLOOD_WAIT_`), `FileLoadOperation.java` (request flags)

## verification

run from the app's tree (the library is its included build), one gradle at a time:

```
/tmp/miogram-gradle.sh :ktproto:ktproto-session:test --tests 'cn.ellerotta.ktproto.session.FakeServerSessionTest' :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.UploadTest' --tests 'cn.ellerotta.ktproto.client.secret.*' ... --continue
FakeServerSessionTest 34, DownloadTest 26, UploadTest 10, FakeSecretPeerTest 5, SecretChatStorageTest 5,
SecretChatsEdgeTest 5, SecretChatsTest 10, SecretFilesTest 4, SecretRekeyTest 3: 0 failures
```

new: `FakeServerSessionTest.aLateAnswerToTheIdACallWentOutUnderFirstCompletesIt` (1.6 s: the server
delays its answer 1.5 s, `bad_msg_notification` 20 for the call makes the session send it again,
the copy is never answered, so only the late answer to the first id completes it; the log has
"sent again as" and no "unknown request" for it) and
`DownloadTest.aPartTimingOutAgainAndAgainIsAskedForUntilItComes` (5.5 s: four -503s on the
second part, the file whole, each offset fetched once). neither was run against the code before
the change; by the code the first hangs there (the late answer was dropped) and the second throws
after the third retry. not run: `./gradlew build`, `scripts/check-all.sh`

## left

- a cancelled call is only forgotten, no `rpc_drop_answer` goes to the server (tgnet sends one), so
  telegram still sends the answer of a cancelled file part
