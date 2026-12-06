# 0251. a part waiting for the window keeps no session

## what

`Download.part` takes the download session of a call (`Lanes.take` of the dc's lanes, journal 0250) once the call has
its place in the dc's `FileWindow`, and gives it back when the call ends, the cdn's calls alike. the producer of
`downloadFile` no longer takes a lane for each part it asks for

## why

the app's test of journal 0250's priorities (miogram journal 1371, `FileDownloadTest.aTilesPhotoGoesBeforeAFileDownloadingByItself`)
passed once and failed once (`Timed out waiting for 10000 ms`): a file fetched ahead asks for up to 8 parts, two of
which go out (`LOW_FILE_CALLS`); the producer had taken a lane for all eight, so the four sessions counted two parts
each while two of them carried nothing. the photo asked for then took the session in turn among the equally busy ones,
in front of which a held call of the file could sit, and waited for it. a part waiting for the window holds no
connection, so it must not count on one

## based on

- https://core.telegram.org/api/files#downloading-files (several connections for the parts of files)

## verification

failing first: the new test on journal 0250's commit (9ddccbc):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest.aPartWaiting*'
aPartWaitingForItsDcsWindowKeepsNoSessionBusy() FAILED
org.opentest4j.AssertionFailedError: the photo waited behind the held calls ==> expected: not <null>
```

this change:

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.DownloadTest' --tests 'cn.ellerotta.ktproto.client.UploadTest'
DownloadTest 52 tests, 0 failed (aPartWaitingForItsDcsWindowKeepsNoSessionBusy 0.366 s); UploadTest 16, 0
./gradlew :ktproto-client:test --tests '*FileWindowTest' --tests '*TransferSpeedTest'
FileWindowTest 5, 0; TransferSpeedTest 7, 0
transfer speed: album behind Low files fetched ahead, flood control above 8: first photo after 864 ms, all four after 1223 ms, everything after 19775 ms, 64 upload.getFile calls, 0 flood waits
transfer speed: album behind Normal files fetched ahead, flood control above 8: first photo after 12061 ms, all four after 18617 ms, everything after 21564 ms, 61 upload.getFile calls, 5 flood waits
```
