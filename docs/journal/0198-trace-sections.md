# 0198. trace sections

## what

- `ktproto-core`: `Tracer` (`begin(name)`, `end()`) and `Tracing.tracer`, null by default. an app sets it once to name the
  library's cpu work in its traces; the library calls it through the inline `traced(name) { }` (`@InternalKtprotoApi`), which
  costs one volatile read while no tracer is set. the names are constants, nothing is built per call
- the sections:
  - `ktproto:encrypt` and `ktproto:decrypt` around `EncryptedMessages.encrypt` and `decrypt` in `MtProtoSession` (aes-ige
    and the message key of every message sent and received)
  - `ktproto:gunzip` around unpacking a `gzip_packed` result and `ktproto:decodeResult` around decoding it into tl objects
  - `ktproto:updatesDecode` around decoding a pushed `Updates` (`TelegramClient.updates()`)
  - `ktproto:updatesApply` around `UpdatesManager` applying a push or a call's result (pts, qts and seq checks, the batch
    built), `ktproto:differenceApply` and `ktproto:channelDifferenceApply` around applying an `updates.getDifference` or
    `updates.getChannelDifference` answer
- every section begins and ends on one thread with nothing suspending in between, as android's `Trace.beginSection` wants

## why

Miogram's system traces from testers (Miogram journals 0874, 0875) show 50 to 70 `DefaultDispatcher-worker` threads burning
seconds of cpu with no section at all: nothing tells the library's decryption and decoding from the app's mapping and
database work. the library stays pure jvm, so it gets a hook and no android dependency; Miogram's `traceLibrary()` points it at
`androidx.tracing.Trace` (Miogram journal 0881)

## based on

- https://developer.android.com/reference/android/os/Trace#beginSection(java.lang.String)
- https://perfetto.dev/docs/data-sources/atrace

## verification

no library test: the hook is wiring. Miogram's release built against this tree (Miogram journal 0881, `:app:assembleProdRelease`
BUILD SUCCESSFUL) and a 25 s system trace on the android 17 cuttlefish had `ktproto:decrypt` 194, `ktproto:encrypt` 118,
`ktproto:gunzip` 116, `ktproto:decodeResult` 116, `ktproto:updatesDecode` 9, `ktproto:updatesApply` 9 and
`ktproto:differenceApply` 3 slices on the app's `DefaultDispatcher` threads. the library's own test suites were not run

## left

- the transport's obfuscation (aes-ctr over every byte) has no section of its own; it shows inside the reading coroutine
