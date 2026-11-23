# 0199. one main session per key, file sessions in the main session's ip version, auth_key_duplicated ends the login

## what

- `406 AUTH_KEY_DUPLICATED` ends the login: from the home dc `TelegramClient` forgets the user and drops every key, the
  home key too (`loggedOut(dropHomeKey = true)`), and emits `AuthorizationChanged(null, "AUTH_KEY_DUPLICATED")` before the
  error reaches the caller; from another dc only that dc's key goes (`resetKey`) and the call runs once more on a new key.
  `UpdatesManager` takes it like a 401 after which the client forgot the user and stops, instead of asking
  `updates.getDifference` again and again on the dead key
- `ClientEvent.AuthorizationChanged` has a `reason`: the error that ended a login nobody logged out of (`SESSION_REVOKED`,
  `AUTH_KEY_DUPLICATED`, ...), null for a login or a log out
- `MainSessions`: one main session per permanent key and dc in the process. a client opening one closes the other
  client's main session of that key and dc first and waits until it closed its connection (`DcSession.closed`, at most
  2 s); the closed client's next call opens one again and closes the other's in turn: never two at once
- file sessions (`fileAddresses`): the dc's `media_only` addresses only, when it has some (before, an unreachable or
  silent media address made them fall back to the main dc's regular addresses with a regular temporary key), and only of
  the ip version of the dc's main session (the home dc's when the dc has no main session; before, ipv4 first whatever the
  main session used). the main session's dialer pins the ip version of each address before it tries it
  (`pinIpVersion`): file sessions connected over the other one close first; a file session whose dial ended in an ip
  version it may no longer take closes that connection and dials again
- `ktproto-testing`: `SessionBehaviour.rejectParallelMainSessions` (the fake ends a key's authorization with
  `406 AUTH_KEY_DUPLICATED` when its api calls other than file transfers come over a second non-media connection while
  the first is still open, after a second's grace for a connection the client just closed); `FakeCluster.revokeAuthorization`
  with `AUTH_KEY_DUPLICATED` answers `406`, the other errors `401` as before

## why

a Miogram tester (realme, android 15, russia, a vpn, two accounts; Miogram journal 0969) was stuck on "Updating…" with
"Telegram error 406: AUTH_KEY_DUPLICATED" on every call of one account. telegram's errors page: the error "is only emitted
if any of the non-media DC detects that an authorized session is sending requests in parallel from two separate TCP
connections, from the same or different IP addresses … the main connection to a non-media DC normally permits only a
single MTProto session … Dedicated file transfer sessions on media DCs are exempt … the user must generate a new auth key
and login again".

the tester's protocol log (`protocol-20261123-143905-855.log`) has two home main sessions of that account's key open for
hours at once, neither of them the shown account's holder: `c4d065bed55d0219` (from 19:36:54, connected 75 times, its
`updates.getDifference` at seq 289 … 349) and `efd2a9a4b9f300d7` (from 20:28:49, `help.getConfig` and
`updates.getDifference` at seq 19 … 107). both outlive every "closing the connection in the background" of the shown
holder (20:49:39, 20:55:38, 21:00:31, 21:03:37, 21:35:00) and both get the 406: `c4d065` first at 20:48:51
(`GetDifference` seq 333 after `updatesTooLong`), `efd2a9` at 20:53:50 (seq 93), then in pairs every minute until the
end; the next process gets it on the stored key at once (00:06:30). they were two clients of one login in one process,
which Miogram left behind (its journal 0969); nothing in the library kept a second client off the key.

the same log has the file sessions of the dc moving between the media and the regular addresses ("the temporary key is
for dc -2, dialed dc 2: making one for it" 30 times, "for dc 2, dialed dc -2" 23 times): the vpn takes every tcp
connect (`198.18.0.1`, `fc00::1`) and black-holes some, "sent nothing on the last connection, trying the next address
first" moves a session on, and a file session on a regular address is a second session talking to the main dc. the main
session went over ipv6 and ipv4 in turns, and a vpn may send the two out different ways, so file sessions on the other
ip version than the main session's are the key in two places. telegram android's download connections take the
download addresses of a dc whenever it has some (`Connection::connect`, `getCurrentAddress(TcpAddressFlagDownload)`) and
every connection of an account one ip version (`lastProtocolIsIpv6`)

## based on

- https://core.telegram.org/api/errors#406-not-acceptable
- https://core.telegram.org/api/files (media dcs for file transfers)
- https://core.telegram.org/constructor/dcOption (`media_only`, `ipv6`)
- telegram android's tgnet `Connection.cpp` (address choice of download connections), `Datacenter.cpp` (`getAuthKey`,
  `authKeyMediaTemp`), `ConnectionsManager.cpp` (`AUTH_KEY_DUPLICATED` drops the dc's keys before a login)

## verification

failing first, from the app tree (`/tmp/watch-run.sh 70 /tmp/authdup-before.log --continue :ktproto:ktproto-client:test
--tests 'cn.ellerotta.ktproto.client.ParallelSessionsTest' --tests
'cn.ellerotta.ktproto.client.TelegramClientTest.authKeyDuplicatedEndsTheLoginAndDropsTheKey' …`): `3 tests completed, 3 failed`

- `twoClientsOfOneLoginNeverHaveTheirMainSessionsOpenAtOnce`: `RpcException: 406 AUTH_KEY_DUPLICATED` on the second
  client's call
- `fileSessionsTakeTheIpVersionOfTheMainConnectionAndFollowIt`: `the file sessions are on the ipv6 media address` (they
  were on the ipv4 one while the main session was on ipv6)
- `authKeyDuplicatedEndsTheLoginAndDropsTheKey`: `expected: <null> but was: <2234>` (the user stayed logged in)

with the fix: `/tmp/watch-run.sh 90 /tmp/authdup-after.log --continue :ktproto:ktproto-client:test
:data:ktproto:testDebugUnitTest :app:testProdDebugUnitTest --tests …`: `:ktproto:ktproto-client:test` 281 tests,
1 failed: `DownloadTest.expiredFileReferencesAreRefreshedOnce` (`expected: <1> but was: <0>` refreshes, a timing test of
parts in flight under load); it passed on the rerun, `/tmp/watch-run.sh 30 /tmp/authdup-dl.log --continue
:ktproto:ktproto-client:test --tests '…DownloadTest' --tests '…ParallelSessionsTest'`: `BUILD SUCCESSFUL in 32s`,
`DownloadTest` 40 tests and `ParallelSessionsTest` 2 tests, 0 failures. the new and changed tests passed in the full
run: `ParallelSessionsTest` (2), `TelegramClientTest.authKeyDuplicatedEndsTheLoginAndDropsTheKey`,
`UpdatesManagerTest.sessionEndedElsewhereStopsTheManager` and `aLoginTelegramEndedForTwoConnectionsAtOnceStopsTheManager`,
`DownloadTest.fileSessionsStayOnTheMediaAddressesWhenTheDcHasSome` (it replaced
`anUnreachableMediaAddressFallsBackToTheRegularOne`, the fall back this change takes away). Miogram built against this
tree (`:data:ktproto` 335 tests, `:app` focused classes 25 tests, 0 failures, its journal 0969). `./gradlew build` and
`scripts/check-all.sh` were not run (the standalone build stops at a dependency verification failure of
`bc-jdk18on-bom-1.80.2.module` in `build-logic`, unrelated)

## left

- a vpn that changes its exit address under one open connection, or sends ipv4 to different exits, can still show the
  login in two places; the library cannot see the public address. sequential use from different addresses is no
  duplicate: a connection that moves gets a new tcp connection, the old one is closed first
- `UpdatesManagerTest.aLoginTelegramEndedForTwoConnectionsAtOnceStopsTheManager` was written with the fix and not run on
  the code before
