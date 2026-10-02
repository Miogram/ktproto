# Progress

Real build and test results per milestone. Each entry quotes the command that was run and a
summary of its actual output.

## M0. Bootstrap (done)

```
./gradlew -p build-logic build
BUILD SUCCESSFUL in 1m 37s
```

## M1. TL runtime (done)

```
./gradlew :ktproto-core:test
BUILD SUCCESSFUL in 56s
tests 17 skipped 0 failed 0
```

## M2. Schema and code generation (done)

```
./gradlew -p build-logic test
./gradlew :ktproto-mtproto:test :ktproto-api:test
scripts/test-summary.py
build-logic (test)       tests    14  skipped   0  failed   0
ktproto-api (test)       tests     8  skipped   0  failed   0
ktproto-core (test)      tests    17  skipped   0  failed   0
ktproto-mtproto (test)   tests     8  skipped   0  failed   0
TOTAL                    tests    47  skipped   0  failed   0
```

Generation report: mtproto.tl 33 constructors / 9 functions (4 skipped, all `Object` based),
api.tl 1569 constructors / 783 functions (0 skipped). The API round-trip test alone checks 4303
samples.

## M3. Crypto (done)

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 59s
ktproto-crypto (test)   tests 18  skipped 0  failed 0
TOTAL (all modules so far)   tests 65  skipped 0  failed 0
```

## M4. Transports (done)

```
./gradlew :ktproto-transport:test
BUILD SUCCESSFUL in 18s
ktproto-transport (test)   tests 11  skipped 0  failed 0
TOTAL (all modules so far)   tests 76  skipped 0  failed 0
```

## M5. Auth key exchange (done)

```
./gradlew :ktproto-session:test :ktproto-testing:test :ktproto-transport:test
ktproto-session (test)     tests 12  skipped 0  failed 0
ktproto-testing (test)     tests  3  skipped 0  failed 0
ktproto-transport (test)   tests 11  skipped 0  failed 0
TOTAL (all modules so far) tests 91  skipped 0  failed 0
```
