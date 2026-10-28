# 0110. the fake config names a web file dc of the cluster

## what

- `FakeTelegramServer.webfileDcId` (4 by default, as before) is the `webfile_dc_id` of the fake
  `help.getConfig`, so tests can point it at a dc of their `FakeCluster` and send
  `upload.getWebFile` there
- test: `DownloadTest.aWebFileGoesToTheDcTheConfigNames`: with dc 1 home and the config naming
  dc 2, `invokeOn(config.webfileDcId, upload.getWebFile(inputWebFileGeoPointLocation ...))` is
  answered by dc 2

## why

the app's bubbles now show telegram's own map pictures of a geoPoint, downloaded with
`upload.getWebFile` on the config's `webfile_dc_id` (app journal 0360). the fake config always
said dc 4, which no fake cluster has, so the app could not test that path. the client needed no
change: `invokeOn(dcId, ...)` already sends any call to a given dc, importing the authorization
there first, and the app reads the file part by part

## based on

- https://core.telegram.org/api/files#downloading-webfiles: "the method upload.getWebFile should
  be called on the DC specified by the webfile_dc_id field of the configuration"
- https://core.telegram.org/constructor/inputWebFileGeoPointLocation

## verification

```
scripts/check-all.sh --no-integration   (its steps, one by one through the shared gradle lock)
BUILD SUCCESSFUL in 3m 46s
tree shaking: ok
TOTAL                                         lines  94.0% (3770/4010)  branches  73.2% (2571/3513)
ktproto-client (test)                         tests   133  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
TOTAL                                         tests   304  skipped   1  failed   0
```

## left

nothing
