# 0145. no resends on a live connection, 128 kb download parts

## what

- `MtProtoSession.onTick`: the resend timer (`resendAfterMillis`, 20 s) sends an unacknowledged
  message again only when its connection read nothing since it went out (`Pending.readAtSend`
  against `MtProtoTransport.bytesRead`). on a connection that keeps reading, the message is looked
  at again an interval later instead. a new connection still sends everything unanswered again
  (`onConnected`), and a connection that answers nothing is replaced as before (the probe's
  `answerTimeoutMillis`, the dead connection check)
- pings (`ping_delay_disconnect`) are never sent again: the timer drops an unanswered one and a new
  connection does not requeue it (`Pending.resend = false`); the next ping goes out on its own
- `DOWNLOAD_PART_SIZE` is 128 kb instead of 512 kb. it still divides 1 mb, and it is the range of a
  cdn file hash (`FakeCdn.HASH_RANGE`), so a cdn part checks against one hash

## why

the app's device replay (miogram journal 0648, `r_protocol_log_direct_excerpt.txt`): on a slow
direct connection the download session logged 22 `re-sending GetFile` against 11 `result File`, and
no -503. a 512 kb part at 25–50 kb/s takes 10–40 s to stream in, telegram sends no `msgs_ack` for
a request whose answer is under way, so after 20 s the session sent the same msg_id again, and the
server sent the part again behind the first: the link carried parts twice. the same log shows three
pings re-sent every 20 s for over a minute (their pongs were gone with an earlier connection).
telegram android's tgnet never resends a request on the connection it went out on ("request
download token is valid, not retrying" in `ConnectionsManager::processRequestQueue`): only a new
connection makes it resend

the part size: the app's progress moves once per finished part. at 50 kb/s a 512 kb part, with
four in flight sharing the link, took 30–50 s before the first number moved. telegram android's
`FileLoadOperation` downloads a big file in `downloadChunkSizeBig` = 128 kb parts, 4 in flight
(512 kb parts only with its experimental parameters or a preload prefix); answers arrive one after
another on the connection, so the first 128 kb lands in about 2.6 s at 50 kb/s

## based on

- telegram android `TMessagesProj/jni/tgnet/ConnectionsManager.cpp` (`processRequestQueue`:
  `maxTimeout`, `connectionToken`), `Connection.cpp` (`hasUsefullData`),
  `TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java` (`updateParams`,
  `downloadChunkSizeBig`, `maxDownloadRequestsBig`)
- https://core.telegram.org/mtproto/service_messages_about_messages (acknowledgments)
- https://core.telegram.org/api/files#downloading-files (limit rules)

## verification

run from the app's tree, one gradle at a time:

```
/tmp/miogram-gradle.sh :ktproto:ktproto-session:test --tests FakeServerSessionTest --tests TemporaryKeysTest :ktproto:ktproto-client:test --tests DownloadTest --tests TelegramClientTest --tests ThumbnailsTest --tests ReconnectTimingTest --tests 'cn.ellerotta.ktproto.client.secret.SecretFilesTest' ... --continue
FakeServerSessionTest 35, TemporaryKeysTest 8, TelegramClientTest 23, ThumbnailsTest 2,
ReconnectTimingTest 4, SecretFilesTest 4: 0 failures; DownloadTest 26, 2 failed
```

the two failures were `redirectedFilesComeFromTheCdnAndAreChecked` and
`idleCdnSessionsAreClosedAndKeepTheirKey` counting 8 cdn parts (the part count of 512 kb parts);
they count the parts of the file's size now, as `aPartTimingOutAgainAndAgainIsAskedForUntilItComes`,
`TelegramClientTest.authorizationIsImportedForFilesOnAnotherDc` and the 1 mb boundary case of
`theServerRejectsRangesThatBreakTheRules` were changed before the run. rerun:

```
/tmp/miogram-gradle.sh :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' ...
BUILD SUCCESSFUL, DownloadTest 26 tests, 0 failures
```

new: `FakeServerSessionTest.aSlowAnswerOnAConnectionThatKeepsTalkingIsNotSentAgain` (2.1 s: no ack,
the answer after 2 s, the server pushing an ack of another id every 100 ms, a 300 ms resend
interval: no "re-sending" and no duplicate request on the server). it was not run against the
code before the change; by the code the call went out again every 300 ms there. not run:
`./gradlew build`, `scripts/check-all.sh`

## left

- a request the server lost while the connection keeps working is only sent again on the next
  connection (tgnet the same); `msgs_state_req` could ask about it, the fake server does not answer
  it yet
- the app's progress still moves per part, not per byte of a part on its way
