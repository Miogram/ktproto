# 0272. a file session is no gap in the updates

## what

- `TelegramClient`: `SessionEvent.NewSession` is `ClientEvent.UpdatesGap` for the main session of the home dc alone, as `Connected`
  already was, not for its file sessions

## why

a log of the app on a phone, ten minutes of use: every file session the server started on the home dc (`new_session_created`) was
followed by `updates.getDifference` on the main one, eight in a row as a screen of media opened its eight sessions, each with the open
channel's `updates.getChannelDifference`. file sessions close when idle, so the next screen did it again: 29 file sessions and 33
differences in one process, a third of them empty.

`new_session_created` says the server lost what it kept for that session. a file session has nothing kept: telegram sends updates to
the connection that last carried an api call, file transfers left out (https://core.telegram.org/api/updates#subscribing-to-updates).
in the same logs all 414 pushes came over the main session, none over a file session. tdlib does the same check
(`Session::on_new_session_created`, `is_main_`).

## verification

- `ParallelSessionsTest.aFileSessionTheServerStartsIsNoGapInTheUpdates`: a download over sessions of its own leaves the count of gaps
  as it was, a main connection dropped after it still is one. red without the check: "the updates were taken for lost"

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-cache :ktproto-client:test --tests '*ParallelSessionsTest*' \
  --tests '*UpdatesManagerTest*' --tests '*TelegramClientTest*' --tests '*DownloadTest*' --tests '*ReconnectTimingTest*' --continue
BUILD SUCCESSFUL in 3m 39s
UpdatesManagerTest: tests="56" skipped="0" failures="0" errors="0"
ParallelSessionsTest: tests="10" skipped="0" failures="0" errors="0"
DownloadTest: tests="56" skipped="0" failures="0" errors="0"
TelegramClientTest: tests="45" skipped="0" failures="0" errors="0"
ReconnectTimingTest: tests="4" skipped="0" failures="0" errors="0"
```

## left

nothing
