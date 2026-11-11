# 0154 - a network switch ends the reconnect wait

## what

the owner's pixel 3a log (0.2.0-b6508e6, ktproto 0.4.2): the vpn (sota connect, a per-app vpn over wifi on which telegram is
blocked) dropped at 08:00:39, every dial went over the bare wifi and timed out after 5 s with a growing backoff, the vpn came back at
08:05:13 (the connect under way failed with `ECONNABORTED`), and the next attempt came only at 08:05:43, 30 s later, and connected
at once

what happened, read in that log and reproduced on the 3a:

- while the app was connected the watcher did its work: the vpn going away is a new default network for the app, `watchNetwork`
  called `reconnectNow` ("reconnecting now, giving up the connect under way" at 08:00:40)
- the app then went to the background and closed its connections (08:01:10), which also stops the watcher, and came back at 08:04:16.
  its `connect` never returned, every dial timed out, and the app registers the watcher only after `connect` returned (app journal
  0667), so nothing heard the vpn come back; the session slept out its 30 s backoff
- `NetworkChanges` was not at fault: a vpn coming up or going down is a new network id of the app's default network and already
  calls `reconnectNow`, and its capability updates of the same network call nothing (journal 0153's addendum). the 1 s floor of
  `retryNow` was not the 30 s either: the wait after 08:05:13 was the backoff itself

the change here, for the case the watcher misses or comes late:

- a connect, a temporary key exchange or a connection that fails with `ECONNABORTED` or "Software caused connection abort" (the
  kernel's word for the local network going away under the socket: a vpn or the default network switched) ends the wait after it
  like `retryNow`: the next attempt comes after the `reconnectDelayMillis` floor instead of the backoff. once in a row: a second
  such failure without a working connection between them waits out the backoff, so a flapping network cannot make attempts every
  second. nothing on the network path can make the kernel report it
- `NetworkChangesTest` gained the vpn case (up over wifi, its capability updates, down, up again under a new network id)

## why

the owner waited 30 s after the vpn was back; the official app connects on the network callback (`ConnectionsManager::setNetworkAvailable`)

## based on

- `man 2 connect` / `recv`: `ECONNABORTED`, "software caused connection abort"
- https://developer.android.com/reference/android/net/ConnectivityManager#registerDefaultNetworkCallback(android.net.ConnectivityManager.NetworkCallback)
  (a per-app vpn is the default network of the apps it covers)
- DrKLO/Telegram `TMessagesProj/jni/tgnet/ConnectionsManager.cpp` (`setNetworkAvailable`)

## verification

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-session:test --tests '*FakeServerSessionTest'
  :ktproto:ktproto-android:test :data:ktproto:testDebugUnitTest --tests '*NetworkWatchTest' --tests '*OutgoingQueueTest'
ktproto-session FakeServerSessionTest 38, 0 failed (new: aConnectTheNetworkSwitchAbortedIsTriedAgainAfterTheFloor: three timeouts
  grow the wait to 4 s, the fourth dial fails with ECONNABORTED, the session answers a call within 2.5 s of it)
ktproto-android NetworkChangesTest 6, SessionFileTest 3, 0 failed (new: aVpnComingUpOrGoingDownOverTheSameWifiIsANewNetwork)
app NetworkWatchTest 2, OutgoingQueueTest 12, 0 failed (app journal 0667)
```

pixel 3a over wireless adb, the vpn toggled in sota connect's own screen, 0.2.0-b6508e6 (before):

| case | vpn seen up (dumpsys) | first answer | wait |
|---|---|---|---|
| connected when the vpn dropped (watcher on), vpn back after 74 s | 08:26:29.4 (tap 08:26:28.2) | 08:26:29.184 | under 1 s |
| background until the app disconnected, vpn off, app resumed, vpn back after 99 s | 08:36:20.5 (tap 08:36:19.4) | 08:36:46.685 | 26.2 s (27.3 s after the tap) |

the same offline case on a release build of the trees with this change and app journal 0667 (0.2.0-b6508e6-dirty), the time from
the tap in sota connect (dumpsys shows the vpn only up to 1.5 s later):

| run | tap | connected | first answer | wait after the tap |
|---|---|---|---|---|
| 1, vpn back after 99 s, last dial failed 3.3 s before | 08:53:15.981 | 08:53:16.663 | 08:53:16.877 | 0.9 s |
| 2, vpn back after 84 s, last dial failed 22.6 s before | 08:58:29.218 | 08:58:29.688 | 08:58:29.914 | 0.7 s |

both came from the watcher (a connect within a second of the vpn, well before the backoff's end); the `ECONNABORTED` shortcut
did not fire in these runs, no dial was under way when the vpn came up

## left

- the session cannot tell a vpn that comes back from one that does not: without the watcher (an app that does not call
  `watchNetwork`) only the `ECONNABORTED` shortcut and the backoff remain
