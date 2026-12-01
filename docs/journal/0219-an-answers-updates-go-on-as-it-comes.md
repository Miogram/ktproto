# 0219. an answer's updates go on as it comes, before a push behind it

## what

- found by miogram's flow tests (its journals 1178, 1180): `TelegramClient.invokeOn` handed a result to its `resultListeners`
  (`UpdatesManager` takes the `Updates` and `affected*` results there) only after `session.call` returned, in the caller's
  coroutine, on the caller's dispatcher. an app calls from its main thread: when that thread was busy, a push the server sent
  right after the answer reached `UpdatesManager` first, and the answer's updates (older, as the server sent them before) were
  applied after it and undid it (a reaction count pushed by another device went back to the one in the user's own answer).
  pushes went their own way too: the session's `unhandled` flow, the client's `rawUpdates`, then a collector on
  `Dispatchers.Default`, so their place among answers was down to scheduling
- `MtProtoSession.invoke(function, onAnswer)`: `onAnswer` takes the result on the receiving side as the answer is decoded,
  before the caller is resumed; `MtProtoSession.onUnhandled` takes each pushed object the same way, so both come in the order
  the session received them
- `TelegramClient`: the home dc's calls hand their results to `resultListeners` through `onAnswer`, the main session of the home
  dc its pushes to `pushListeners` through `onUnhandled` (set as it is followed, cleared when another is or on `disconnect`)
- `UpdatesManager` queues pushes from `pushListeners` as their bytes (decoded in its own loop, as `updates()` decodes them,
  the bound of queued pushes kept) and results from `resultListeners`, one inbox in the order received. `updates()` and
  `rawUpdates` stay for other collectors

## tests

- `UpdatesManagerTest.anAnswersUpdatesGoOnBeforeAPushBehindItWhileItsCallerWaits`: the caller's dispatcher held from before the
  answer until after a push behind it (a call after it on the same connection came back first): the answer's count (2), then
  the push's (7). red before the change (`[7, 2]`)
