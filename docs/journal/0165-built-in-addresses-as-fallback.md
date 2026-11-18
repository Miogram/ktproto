# 0165 - built-in addresses as a fallback

## what

- a dc's dialer tries the addresses of the server's last config first and then the built-in ones of
  `ClientConfig.dcs`, instead of the built-in ones only when the server's list has none for the dc (review L14 of
  18 november)

## why

`help.getConfig` replaces the stored addresses. a list that leads nowhere (a hostile home dc, or a config of a
broken moment) made every later dial of that dc fail, also after a restart, until the app cleared its storage. the
dialer already races addresses in order and moves past dead ones (journal 0043, `Dialer`), so the built-in ones go
last and cost nothing while the server's work

## based on

- https://core.telegram.org/api/datacenter (addresses from `help.getConfig`, the built-in ones to start with)
- review `docs/11-18-sec-review.md`, L14

## verification

new test `DownloadTest.aServerListThatLeadsNowhereFallsBackToTheBuiltInAddresses`: dc 2 announces only a closed
port, the client stores it, the connections drop, and the next call must reach the dc

before (client sources of the tree before this series):

```
$ ./gradlew :ktproto-client:test --tests '*DownloadTest.aServerListThatLeadsNowhere*' …
DownloadTest > aServerListThatLeadsNowhereFallsBackToTheBuiltInAddresses() FAILED
kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 20000 ms
```

after (the client module run once with the other client fixes of this review):

```
$ ./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 2m 44s
ktproto-client (test)                         tests   264  skipped   0  failed   0
```

## left

- the stored list itself is still replaced by every config; only dialing falls back
