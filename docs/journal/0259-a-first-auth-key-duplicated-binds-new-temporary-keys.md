# 0259. a first auth_key_duplicated binds new temporary keys instead of ending the login

## what

- `TelegramClient.duplicated`: with perfect forward secrecy, the first `406 AUTH_KEY_DUPLICATED` for a call drops the
  stored temporary keys of the dc's permanent key and closes the dc's sessions on it (`dropTemporaryKeys`), so each binds
  a new temporary key and starts a new server session, and the call runs once more. the refused keys are kept by no
  session that closes after the refusal (`refusedTemporaryKeys`). another call refused on a key already dropped only runs
  again. the same answer for the call on the newly bound key ends the login as before (journal 0199): from the home dc
  the user is forgotten, every key dropped and `AuthorizationChanged(null, "AUTH_KEY_DUPLICATED")` emitted; from another
  dc its key goes and the call runs once more. without pfs the permanent key encrypted the call and the first answer ends
  the login, as before
- the log says which key it was: `AUTH_KEY_DUPLICATED for GetFile on the temporary key <id> (dc -2) of the permanent key
  <id> of dc 2: its temporary keys go, the call runs once more on a newly bound one`, and for the end of a login
  `… again, on the temporary key <id> (dc 2) of the permanent key <id> bound since, of the home dc: logged out, the key is
  dropped` or `… on the permanent key <id> …`

## why

the tester of journal 0258 was logged out by a single 406 (`protocol-log-previous.txt`):

```
22:55:00.707  connected (session 3ccb966504add11b)
22:55:00.708  -> InvokeWithLayer > InitConnection > GetFile (msg 6b22d074b53f7cec, seq 3)
22:55:01.432  <- new_session_created (first msg 6b22d074b4fdf3b4)
22:55:01.432  <- rpc_error 406 AUTH_KEY_DUPLICATED for GetFile
22:55:01.444  AUTH_KEY_DUPLICATED on the home dc: logged out, the key is dropped
22:55:01.448  creating auth key for dc 2 (149.154.167.41:443)
```

the 406 came on a new download session's first call. that session logged neither "the temporary key is for dc -2, dialed
dc 2" nor a key exchange, so it went on with the stored media key (dc -2) on a media address: not the key in parallel
use, which was the main session's bound regular key (dc 2, "expires at 1797521806"), on two connections of the main
session (journal 0258) and on three file sessions on the regular address (uploads `984151937bc9fefe` and
`b3ca637ba0dbd56a`, download `f1e77a04ba4fafc7`, all reconnected at 22:55:00.710 to .719). telegram's verdict is about
the login, not about one temporary key. whether it had ended the login for good the log cannot say: 12 ms after the 406
the client dropped the permanent key and made a new one

telegram's page says the authorization is invalidated, but one 406 is often a false alarm after a reconnect race: here
it came on a key that was not in parallel use, the moment every session of the login dialed again after the vpn came
back. a wrong logout costs the user a new login and their secret chats, a new temporary key one exchange. so the first one
drops the temporary keys and runs the call again. a login that telegram did end answers the next calls with a 401 or
the 406 again, which still end it here (the 0199 tester got the 406 on every call for hours). a second answer on a key
bound after the first is the evidence that it is the login and not one key

## based on

- https://core.telegram.org/api/errors#406-not-acceptable
- https://core.telegram.org/api/pfs (temporary keys may be dropped and bound again at any time)
- https://core.telegram.org/api/datacenter#parallel-sessions

## verification

failing first, the new test on the client of 123bd1a, on the build pc through the app's wrapper:

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-client:test --tests 'cn.ellerotta.ktproto.client.TelegramClientTest.authKeyDuplicated*'
TelegramClientTest > authKeyDuplicatedOnceOnATemporaryKeyBindsANewOneAndKeepsTheLogin() FAILED
    cn.ellerotta.ktproto.session.RpcException: 406 AUTH_KEY_DUPLICATED (users.getUsers)
2 tests completed, 1 failed
```

`authKeyDuplicatedOnceOnATemporaryKeyBindsANewOneAndKeepsTheLogin`: the home dc answers `users.getUsers` once with the
406; the call returns the user, the login and the permanent key stay, one more temporary key is bound, the stored one is
not the refused one, no `AuthorizationChanged` comes, and the log names the temporary and the permanent key.
`authKeyDuplicatedEndsTheLoginAndDropsTheKey` (every call of the login refused) still ends the login with every key

with the change, `TelegramClientTest`, `ParallelSessionsTest` and `UpdatesManagerTest` (43, 8 and 51 tests, 0 failed),
then the session and client suites together with journal 0258:

```
MIOGRAM_PC=1 /tmp/wt-gifts-gradle.sh -Pkotlin.daemon.jvmargs=-Xmx5g --continue :ktproto:ktproto-session:test :ktproto:ktproto-client:test
BUILD SUCCESSFUL in 11m 13s
ktproto-session: 118 tests, 0 failed; ktproto-client: 354 tests, 0 failed
```

## left

- the run on a new key costs a key exchange and a binding on each session of the dc, and a moment without a main session
- not seen against telegram: the fake cannot say whether telegram answers the next call on a new key, a 401 or the 406
