# 0036. polling open channels

## what

- `UpdatesManager.openChannel(id)` and `closeChannel(id)`: while a channel is open the actor
  puts it behind at its poll time, so `updates.getChannelDifference` runs; the next poll comes
  after the `timeout` of the answer (empty, difference or too long), `channelPollMillis` (30 s)
  until telegram gave one. polls stop on `closeChannel` and on log out
- only channels with a known pts are polled (seen in updates or added with `rememberChannel`)

## why

https://core.telegram.org/api/updates: big channels do not push every post to every member, the
client asks while the user looks at them. this was the open end of journal 0030

## verification

- `./gradlew :ktproto-client:test`: 36 tests; `UpdatesManagerTest.openChannelsArePolled` gets two
  posts that were never pushed once the channel is open, and nothing after `closeChannel`
