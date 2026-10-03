# 0038. session ended elsewhere

## what

- `TelegramClient.invokeOn` handles a 401 `RpcException`: a logout error (`AUTH_KEY_UNREGISTERED`,
  `AUTH_KEY_INVALID`, `SESSION_REVOKED`, `SESSION_EXPIRED`, `USER_DEACTIVATED`,
  `USER_DEACTIVATED_BAN`) from the home dc for a call made while logged in clears `userId` and
  `authorizedDcs`, persists the session and emits `ClientEvent.AuthorizationChanged(null)`, then
  the error reaches the caller. only the first such error emits: the user id the call started
  with must still be the stored one, so a login that finished meanwhile is not undone either
- the same error on another dc whose authorization was imported drops that dc from
  `authorizedDcs` and runs the call again once, which imports again. if the home dc is logged out
  too, the export fails with 401 there and the logout above happens
- `SESSION_PASSWORD_NEEDED` (a step of the login) and `AUTH_KEY_PERM_EMPTY` (temporary keys) are
  401 but not logouts
- `UpdatesManager` no longer stops on every 401 of its own calls: it clears its state only when
  the client has logged out (`client.userId == null`) or on `AuthorizationChanged(null)`, other
  401s retry with the backoff. both paths clear the same state, so seeing both is harmless
- `FakeCluster.revokeAuthorization(userId, error, dcId)`: the keys of the user (or only those of
  one dc) lose their authorization and answer `401 error` from every method that needs a login,
  including the update methods of `FakeUpdates`, until they log in again

## why

when the user terminated the session on another device or the account was deleted, every call
failed with 401 but `AuthorizationChanged` came only from an `auth.logOut` of the app itself, so
the app kept showing a logged in ui with a dead session, and the stored session still claimed a
user

## based on

- https://core.telegram.org/api/errors#401-unauthorized
- https://core.telegram.org/api/datacenter (authorization transfer)
- https://core.telegram.org/method/account.resetAuthorization

## verification

- `./gradlew :ktproto-testing:test :ktproto-client:test`: ktproto-client 39 tests, ktproto-testing
  6 tests, no failures; the new `sessionEndedElsewhereLogsOut`,
  `importedAuthorizationIsRenewedAfterA401` and `sessionEndedElsewhereStopsTheManager` passed,
  `passwordFinishesTheLogin` sees exactly one `AuthorizationChanged` (the login)
- `./gradlew build`: 147 tests, 0 skipped, 0 failed

## left

- `resetKey` on the home dc (transport -404) also forgets the user but emits only `AuthKeyReset`,
  not `AuthorizationChanged(null)`
