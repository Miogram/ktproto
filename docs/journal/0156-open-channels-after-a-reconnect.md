# 0156 - open channels are fetched right after a reconnect

## what

- the owner: "sometimes I can't get updates", in a supergroup with a userbot editing his messages. his log of 12 november (0.2.1,
  ktproto 0.4.4) shows every push of that minute reached the client (eight `Updates` from 09:28:09 to 09:28:15, a non-empty
  `updates.getChannelDifference` when the chat opened at 09:28:14.8); what was lost there was lost in the app's chat screen (app
  journal 0684)
- reading the paths that could lose channel updates turned up one gap in the library: an open channel (`openChannel`) is polled
  after the `timeout` telegram returned with its last difference, often 30 s or more. after a reconnect, posts and edits pushed into
  the connection that went away showed up only at that poll, unless a later push of the channel revealed the pts gap.
  `updates.getDifference` covers the common box only
- `UpdatesManager` now schedules the poll of every open channel for right after the common difference whenever the client reports
  a gap (`ClientEvent.UpdatesGap`: a new connection, a new session, `connect` after `disconnect`), as telegram android loads the
  difference of the open chat on a reconnect

## why

an open chat must not miss what came while the connection was being replaced

## based on

- https://core.telegram.org/api/updates#subscribing-to-updates-of-channels-supergroups
- https://core.telegram.org/api/updates#recovering-gaps

## verification

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests '*UpdatesManagerTest' :app:testProdDebugUnitTest --tests '*ChatLivePagesTest'
ktproto-client UpdatesManagerTest 34, 0 failed (new: anOpenChannelIsFetchedRightAfterAReconnect: telegram's timeout 60 s, a post
  not pushed, the connections dropped: the post arrives within 10 s)
app ChatLivePagesTest 2, 0 failed (app journal 0684)
```

## left

- channels that are not open still wait for a push that reveals the gap, a `updateChannelTooLong` or the dialogs list, as before
