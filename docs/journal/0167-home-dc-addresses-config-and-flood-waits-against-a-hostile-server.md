# 0167 - home dc, addresses, config and flood waits against a hostile server

findings L13, L14, L17 and L18 of the security review of 18 november 2026
(`docs/11-18-sec-review.md`), the rest of L7 of the review of 10 november 2026

## what

- L13: `FloodWaitException.local` (new, default false) marks the error the client makes itself for
  the rest of an earlier flood wait without asking the server (`FloodGate.Closed.error`); `qrLogin`
  no longer takes such an error as "the dc answered" and keeps the home dc
- L14: the dialer of a dc tries the server's addresses first and then the built-in ones of
  `ClientConfig.dcs` it does not already have, not the built-in ones only when the server named none
- L17: the config's lifetime is the server's `expires - date` measured on this device's clock (1 s
  to a day); a stored config counts at most a day ahead
- L18: the flood wait a call has waited is counted in a `Long`, so two waits that add up past
  `Int.MAX_VALUE` seconds fail the call instead of wrapping below the threshold
- testing: `FakeTelegramServer.clockOffsetSeconds` shifts `date` and `expires` of `help.getConfig`

## why

- a server that closed `auth.importLoginToken` with a long flood wait and then answered a qr login
  with `loginTokenMigrateTo` a dc nobody reaches had the session stored on that dc
- a home dc that announced only dead addresses left the session without a way back until its
  storage was cleared
- with the device clock ahead of the server's by more than the config's lifetime, `help.getConfig`
  was fetched and the session rewritten every second
- `FLOOD_WAIT_1` followed by `FLOOD_WAIT_2147483647` made the sum negative, and the call waited
  about 25 days instead of failing

## verification

new tests: `QrLoginTest.aFloodWaitTheClientMadeItselfDoesNotMoveTheHomeDc`,
`TelegramClientTest.aServerDcListThatLeadsNowhereLeavesTheBuiltInAddresses`,
`aConfigExpiredOnlyByTheDevicesClockIsNotFetchedEverySecond` and
`floodWaitsThatAddUpPastAnIntFailTheCall`

```
./gradlew :ktproto-client:test
BUILD SUCCESSFUL in 4m 52s
scripts/test-summary.py
ktproto-client (test)                         tests   244  skipped   0  failed   0
```

## left

`downloadFile` still waits out the `FLOOD_WAIT` of a part with no threshold, as before
