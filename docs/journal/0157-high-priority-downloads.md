# 0157 - high priority downloads take the slot first

## what

- the app's tester: the sticker and emoji panels' pack icons show for a long time after the panel opened, "lottie
  previews should be instant" (app journal 0741). a pack icon is a few kilobytes, but `downloadFile` gave a dc's 5 small
  slots (`small_queue_max_active_operations_count`) in the order of asking, and files up to 20 mb count as small: a few
  photos, a video or a stream held open by a paused player took every slot, and the icons waited behind all of them
- `downloadFile(priority = DownloadPriority.High)`: the queue of a dc (`DownloadQueue`, per dc and small or large as
  before) orders its files by priority: high ones first, the newest of them first
  (each high entry counts a value up), then normal ones in their order of asking. the
  first `limit` have a slot. a normal download that falls past the limit asks for no new part until it has a slot again;
  its parts in flight still arrive and are emitted
- a changed limit counts from the next download that starts or ends on the queue (it used to make new semaphores and
  leave the running downloads their old slots); telegram reads the limit on every check the same way
- `Normal` is the default, so every other caller keeps its order

## why

thumbnails and stickers are what a screen shows now: a priority queue starts them ahead of
media and pauses what falls behind, so a sticker never waits for a video

## based on

- https://core.telegram.org/api/files#downloading-files
- https://core.telegram.org/api/config (`small_queue_max_active_operations_count`)

## verification

```
/tmp/miogram-gradle.sh :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' ...
ktproto-client DownloadTest 35, 0 failed (new: aHighPriorityFileIsAskedForAheadOfTheWaitingOnesAndWhileOneIsOnItsWay: one
  slot, a normal file held open after its first part, another waiting: a high one gets its first part at once, before
  the waiting one; highFilesGetSlotsFirstTheNewestFirstAndNormalOnesPastTheLimitWait; downloadQueuesAreKeptPerDcAndSize
  rewritten for the new queue)
```

the app's `PackIconsTest` (app journal 0741) measures the icons behind a running and a waiting download on the app's
fake server

## left

- a part already in flight on a download session is not overtaken: a small file asked for on the same connection waits
  for the parts before it
