# 0062. logout drops the keys of other dcs

## what

- a logout, own (`auth.logOut`) or from elsewhere (a logout 401 from the home dc while logged
  in), now also drops the auth keys of every other dc with their salts and closes their
  sessions; they are created again on the next call there. before, only `userId` and
  `authorizedDcs` were cleared and the keys with the imported authorizations stayed
- the home key stays after `auth.logOut` and after `AUTH_KEY_UNREGISTERED`; it is dropped after
  the other logout errors (`AUTH_KEY_INVALID`, `SESSION_REVOKED`, `SESSION_EXPIRED`,
  `USER_DEACTIVATED`, `USER_DEACTIVATED_BAN`), so the next login runs on a new key
- `sessionFor` registers a new session only if its key is still the stored one; a logout or a
  key reset while the session was being created fails that call with `SessionClosedException`,
  which `invokeOn` repeats once on a new key

## why

the keys of other dcs carry authorizations imported for the old account, and the client cannot
tell what the server still accepts on them. after a logout, calls to such a dc without a login
(`invokeOn`, downloads) still ran as the old account: `FakeCluster`, whose `auth.logOut` ends
only the authorization of the key it is called on, answered `users.getUsers(inputUserSelf)` on
dc 1 with the old user. a new key per dc after a logout makes that impossible whatever the server
keeps

home key, the choice between dropping it and calling `auth.logOut` on it: the page of each error
says what happened to the authorization, not whether the key can log in again. a dropped key
costs one key exchange (with pfs the permanent key never encrypts messages anyway) and relies on
nothing, while `auth.logOut` on a key whose authorization the server already ended relies on
unspecified server behaviour. so the key is dropped. `AUTH_KEY_UNREGISTERED` ("the specified
authorization key is not registered in the system") is exactly what a key that never logged in
gets, so such a key is kept and logs in again like a new one

## based on

- https://core.telegram.org/api/errors#401-unauthorized and the descriptions in
  https://core.telegram.org/api/errors.json (`AUTH_KEY_UNREGISTERED`: the key is not registered;
  `SESSION_REVOKED`, `SESSION_EXPIRED`, `USER_DEACTIVATED*`: the authorization or account ended)
- https://core.telegram.org/api/datacenter#authorization-transfer (an authorization imported on
  another dc belongs to that dc's key)
- https://core.telegram.org/method/auth.logOut

## verification

- before the fix, `./gradlew :ktproto-client:test --tests '*TelegramClientTest*'`: 13 tests,
  3 failed: `sessionEndedElsewhereLogsOut` (`a revoked home key and the imported keys are
  dropped ==> expected: <[]> but was: <[2, 1]>`), `unregisteredHomeKeyStaysAfterALogoutElsewhere`
  (`expected: <null> but was: <4660812907453589184>`, the dc 1 key) and
  `logOutDropsTheKeysOfOtherDcs` (`the key with the imported authorization is gone`)
- after: `./gradlew :ktproto-client:test`: 83 tests, 0 failed
- `./gradlew :ktproto-client:test --tests '*TelegramClientTest' --rerun` three times: 13 tests,
  0 failures each time (5.9 s, 5.9 s, 5.8 s)

## left

- whether telegram ends the imported authorizations on other dcs with `auth.logOut` is not
  documented; the client no longer depends on it
