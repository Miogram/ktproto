# 0169 - logout forgets the config

## what

- a logout drops the stored config and the one kept in memory; the next connect fetches `help.getConfig`, the dc
  addresses stay (review L21 of 18 november)
- testing: `FakeTelegramServer.autologinToken` is sent in `help.getConfig`

## why

the config carries the logged in user's `autologin_token`. it stayed in the session file and in memory after a
logout, where the next user of the app (whose connect returned the kept config) or a reader of the file found it

## based on

- https://core.telegram.org/constructor/config (`autologin_token`), https://core.telegram.org/api/url-authorization
- review `docs/11-18-sec-review.md`, L21

## verification

new test `TelegramClientTest.logOutForgetsTheConfigWithItsAutologinToken`: the stored config is gone after
`auth.logOut`, and the next connect returns a config without the token

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*TelegramClientTest.logOutForgets*' …
logOutForgetsTheConfigWithItsAutologinToken(): actual value is not null ==> expected: <null> but was: <[30, 36, 26, -52, …
```

after (the whole series; `ktproto-android` and `ktproto-testing` too):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
$ ./gradlew :ktproto-android:test :ktproto-testing:test
BUILD SUCCESSFUL in 12s
ktproto-android (testDebugUnitTest)           tests     9  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
```

## left

nothing
