# 0146. security review of 10 november 2026

## what

- `docs/10-11-sec-audit.md`: the findings of a review of the whole library at `5b017ef` (0.2.1): no
  high, 4 medium, 15 low and one documented decision, each with its place, the attack, a fix and a
  box that the fixing commit ticks; what was checked and found clean; the two reproductions
- every item says how sure it is: `[run]` reproduced, `[read]` the lines read a second time,
  `[once]` found in one reading and not checked again
- NOTES "security review", README and the map in AGENTS point to the file
- no code changed

## why

a review was asked for. proxies (journal 0143) and secret chats (journals 0134 to 0142) are newer
than the review of 5 november 2026 (Miogram's `docs/SECURITY.md`): M3 and M4 are in secret chats,
and M1 is reached through the proxy handshakes and `pingProxy`. the file is named by its date so
the next review gets its own

## based on

- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/mtproto/description
- https://core.telegram.org/mtproto/auth_key
- https://core.telegram.org/mtproto/mtproto-transports
- https://core.telegram.org/api/end-to-end, https://core.telegram.org/api/end-to-end/pfs,
  https://core.telegram.org/api/end-to-end/seq_no
- https://core.telegram.org/cdn
- https://core.telegram.org/api/srp

## verification

M1 and M2 were run against `ktproto-core-0.2.1.jar` and `ktproto-transport-0.2.1.jar` (zulu jdk 26,
macos arm64) with two single file java programs that are not kept; the audit's "reproductions"
describes them

```
java -cp <jars> HangPoc.java
ended with TransportClosedException
withTimeout(1000 ms) around readExactly returned after 7955 ms (silent peer closes at 8000 ms)
```

```
java -Xmx128m -cp <jars> VecPoc.java
max heap 128 MiB, frame 16 MiB, vector count 16777212
result: java.lang.OutOfMemoryError: Java heap space
java -Xmx160m -cp <jars> VecPoc.java
max heap 160 MiB, frame 16 MiB, vector count 16777212
result: cn.ellerotta.ktproto.tl.TlDecodeException: need 4 bytes at 16777216, only 0 left
```

a first run of M2 with a zero filled array did not fail at 96 mib (the jvm caches the boxed zero);
with `0x5a` bytes it fails at 96 and 128 mib

a search of the tracked files and of `git log --all -p` for an api hash assigned as 32 hex digits
found 0 lines; no `local.properties`, keystore or pem file was ever added

the build, with only docs changed:

```
./gradlew build --console=plain -q
exit=0
scripts/test-summary.py
ktproto-android (testDebugUnitTest)           tests     7  skipped   0  failed   0
ktproto-api (test)                            tests    22  skipped   0  failed   0
ktproto-client (test)                         tests   194  skipped   0  failed   0
ktproto-core (test)                           tests    28  skipped   0  failed   0
ktproto-crypto (test)                         tests    39  skipped   0  failed   0
ktproto-mtproto (test)                        tests    10  skipped   0  failed   0
ktproto-secret (test)                         tests     6  skipped   0  failed   0
ktproto-session (test)                        tests    77  skipped   0  failed   0
ktproto-testing (test)                        tests    12  skipped   0  failed   0
ktproto-transport (test)                      tests    21  skipped   0  failed   0
```

the summary's rows for `build-logic` and `integration-tests` are left out: their result files are
of 9 november and 6 october, this build did not run them

not verified: every `[once]` item, and the consequences marked `[once]` inside the others. nothing
was tried on a device or against telegram

## left

- every box in `docs/10-11-sec-audit.md`. M2 first (the only crash reachable before
  authentication; `TlReader` and `AuthKeyExchange.receive`), then M1, M3 and M4
- the `[once]` items need a second look, and a test through the fake server, before or with their fix
