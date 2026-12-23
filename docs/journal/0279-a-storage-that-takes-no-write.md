# 0279. a storage that takes no write

## what

- `TelegramClient` goes on when `SessionStorage.save` throws: the failure is logged once and the session, as it is by then, is saved
  again after 1 s, then 2 s, up to every 60 s, until a save lands; `close()` tries once more
- `PeerCache` the same with its peers; a failed save no longer ends its saving, and `close()` ends with peers that did not land
- `UpdatesManager.close()` ends when its last save throws, the state in `state` stays the one that was saved

## why

an android phone whose disk is full: every save throws `IOException: No space left on device` from `AtomicFile`. most saves come in
coroutines of the client's own (new salts, a new temporary key, one that expired, the dc list of `help.getConfig`), which have no
handler, so an app ended about 3 s after each of its starts. a save inside a call failed the call: a login telegram had accepted was
an error to the app, `ClientEvent.AuthorizationChanged` never came and the user was asked for another code. a release of a client
that could not save its peers never got to `close()` it, so its connections stayed

## decisions

- a storage is a copy for the next start. what telegram answered is true whether the copy landed or not, so no save fails a call
- the save is tried again by itself, not only with the next change: a login changes the session once, and a client at rest changes
  it with the next salts, up to an hour later. a process that ended in between would have lost the login although there was room again
- no event for it: the app hands in the storage and sees what it throws first

## verification

on the build pc:

- `TelegramClientTest.aStorageThatTakesNoWriteEndsNoLoginAndGetsItOnceItDoes`: a storage that throws from the first save on. connect
  and login go through, a call is answered, nothing is stored; once it takes writes the session with the user is there within 20 s
  without another change, and the next client starts logged in
- `TelegramClientTest.aCloseSavesWhatTheStorageRefusedBefore`
- `PeerCacheTest.peersAFullDiskDidNotTakeAreSavedOnceItDoes`: tried at least twice by itself, the peers known all the same, kept once
  the storage takes them, and a close with ones it refuses ends

## left

`SecretChats` still fails a send whose chat it cannot save: sequence numbers that were used and not kept would be used again after a
restart
