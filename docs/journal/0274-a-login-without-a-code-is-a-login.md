# 0274. a login without a code is a login

## what

- `TelegramClient`: an `auth.sendCode` answered with `auth.sentCodeSuccess` records the login inside it as `auth.signIn`'s answer is:
  the user and the home dc stored, `ClientEvent.AuthorizationChanged` sent
- `FakeCluster.futureAuthTokens`: `auth.logOut` hands out a `future_auth_token`, the user's next `auth.sendCode` with it logs in
  without a code or, with a password set, asks for that alone

## why

a client that keeps the token of a logout or a login gives it back with the phone number the next time
(https://core.telegram.org/api/auth#future-auth-tokens), and telegram logs it in at once. the key was logged in on the server then,
but `userId` stayed null, nothing was stored and no event came: an app waited for a login that had happened, and after a restart
the client was a stranger to its own key.

only `auth.authorization` as the whole result was looked at. `QrLogin` records the one inside `auth.loginTokenSuccess` itself

## decisions

- in `afterCall`, where every other login is recorded, not by a call of the app's: it holds for whoever sends the method.
  `auth.authorizationSignUpRequired` inside is no login and stays the caller's

## verification

- `TelegramClientTest.aFutureAuthTokenLogsInWithoutACode`: an account of dc 1 logs in, logs out and comes back with the token of the
  logout alone, stored for the next client, one event for each step; a token that is not known gets a code as ever

```
./gradlew :ktproto-client:test --tests '*TelegramClientTest*' --tests '*PasswordTest*' --continue
BUILD SUCCESSFUL
TelegramClientTest: tests="46" skipped="0" failures="0" errors="0"
PasswordTest: tests="2" skipped="0" failures="0" errors="0"
```

## left

nothing
