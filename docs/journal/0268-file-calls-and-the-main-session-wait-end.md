# 0268. a file call and a file session's wait for the main session end

## what

- `awaitMainSession` (`TelegramClient`): a file session about to dial waits for a main session that gets no answer
  15 s at most (`MAIN_SESSION_WAIT_MILLIS`), then dials all the same; the wait's start says the limit, its end says
  whether the main session got answers again or the wait ran out, and after how long
- a download part's call (`Files.kt`, `answer`) unanswered for 15 s is logged (`upload.getFile of 128 kb at 0 on
  download2 of dc 4 unanswered for 15000 ms`); one unanswered by its deadline, 30 s and a second for every 16 kb of the
  part (38 s for 128 kb, 94 s for 1 mb), is given up, its place in the dc's window and its session freed, and the part
  asked again at once on the least busy session of the dc (`FilePartUnansweredException`, counted against `retries`)
- every line a session logs ends with its dc and kind, ` · dc 2 main`, ` · dc 4 download3`, ` · cdn dc 201 lane 0`, so a
  log of many sessions tells which one went quiet

## why

a tester on 0.3.8 r28 (2172), vivo V2405A, android 17, wifi and a vpn: pictures stayed on their ring and chats did not
update, opening a picture whole helped for a while. his protocol log and logcat (19 december):

- 00:30:04 three videos of 9 to 10 mb start downloading ahead (low priority); 00:30:59 the media health line counts 79
  downloads, the oldest 58 s; 01:00:40 137, the oldest 1835 s; the videos end at 01:01:17 and 01:01:34 after 1872 and
  1890 s. 21 files were saved in the 10 hours of the log
- 00:51:10 to 00:52:05 the main session of dc 2 gets nothing on any connection: `nothing received 4002 ms after a call,
  reconnecting`, then after 6, 8, 10, 12 s, on 149.154.167.41 and .51 (ipv6 unreachable); meanwhile `the main session
  of dc 2 gets no answer: a file session of dc 4 waits for it before dialing` (00:51:15) and of dc 2 (00:51:15,
  00:51:21): the downloads of the screen waited for the main session with no limit. at 00:52:05 the answers of the
  silent connections came all at once (`29 calls held since the stall go on connection 7`, `rpc_result for cancelled
  …`)
- 00:52:34 `re-sending GetFile …, taken on a connection that ended: the server answered it and the answer was lost`,
  00:52:39 `no pong 5002 ms after a call …, nothing arrives: the file session waits on connection 2` and 3
- nothing 0.3.8-specific shows: no invalid or undecodable message, no native crypto error, no read failure other than
  closed and reset sockets of the vpn's path

on the emulator (the owner's login, build 2185, emulator console `network speed 256:full`) an uplink capped at 256 kbit/s showed the same: the
server quick-acked a file session's `upload.getFile` and answered its ping, and the part never came for 50 s, its
download's ring spinning. nothing bounded either wait: a part's call keeps its place until the dc answers
(`ABANDONED_PART_MILLIS` only when the file no longer wants it), and the main-session wait ended only when that session
got through. so one quiet path held the dc's download slots, every picture behind them waited, and the app being sent to
the background, where its connections close, stretched it to half an hour

## verification

failing first: the two new tests on a copy of this change with both bounds taken out (the wait for the main session
unbounded, the part's call awaited without a deadline), on the build pc:

```
/tmp/standalone-gradle.sh /tmp/ktp-red :ktproto-client:test --tests '*DownloadTest.aPartWhoseAnswerNeverComesIsAskedAgain' \
  --tests '*ParallelSessionsTest.fileSessionsDialOnceTheirWaitForASilentMainSessionIsOver' --continue
DownloadTest > aPartWhoseAnswerNeverComesIsAskedAgain() FAILED: the part was never asked again
ParallelSessionsTest > fileSessionsDialOnceTheirWaitForASilentMainSessionIsOver() FAILED: no download in 20 s while the
  main session gets no answer
2 tests completed, 2 failed
```

this change:

```
/tmp/standalone-gradle.sh ktp-stall :ktproto-client:test --tests '*DownloadTest' --tests '*ParallelSessionsTest' \
  --tests '*ReconnectTimingTest' --tests '*TelegramClientTest' --tests '*TransferSpeedTest' --continue
121 tests completed, 1 failed: ReconnectTimingTest.networkChange, which looked for the line `reconnecting now` exactly; it
  and three `none { it == … }` checks of session lines in it and TelegramClientTest now match the start of the line
the two new tests, ReconnectTimingTest and TelegramClientTest again: BUILD SUCCESSFUL, 49 tests 0 failed
(aPartWhoseAnswerNeverComesIsAskedAgain 2.8 s, fileSessionsDialOnceTheirWaitForASilentMainSessionIsOver 6.6 s)
```

## left

- the app's download queue keeps a file's slot while the app is in the background and its connections are closed, so
  files asked for before stay "in flight" for as long (137 at 01:00:40)
- a part asked again goes to the least busy session, which may be the quiet one again when the others are as busy
