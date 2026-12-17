# progress

real build and test results per milestone. each entry quotes the command that was run and a
summary of its actual output

## M0. bootstrap (done)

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

## M2. schema and code generation (done)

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

generation report: mtproto.tl 33 constructors / 9 functions (4 skipped, all `Object` based),
api.tl 1569 constructors / 783 functions (0 skipped). the API round-trip test alone checks 4303
samples

## M3. crypto (done)

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 59s
ktproto-crypto (test)   tests 18  skipped 0  failed 0
TOTAL (all modules so far)   tests 65  skipped 0  failed 0
```

## M4. transports (done)

```
./gradlew :ktproto-transport:test
BUILD SUCCESSFUL in 18s
ktproto-transport (test)   tests 11  skipped 0  failed 0
TOTAL (all modules so far)   tests 76  skipped 0  failed 0
```

## M5. auth key exchange (done)

```
./gradlew :ktproto-session:test :ktproto-testing:test :ktproto-transport:test
ktproto-session (test)     tests 12  skipped 0  failed 0
ktproto-testing (test)     tests  3  skipped 0  failed 0
ktproto-transport (test)   tests 11  skipped 0  failed 0
TOTAL (all modules so far) tests 91  skipped 0  failed 0
```

## M6. encrypted session (done)

```
./gradlew :ktproto-session:test --rerun   (three runs)
ktproto-session (test)   tests 31  skipped 0  failed 0
TOTAL (all modules so far)   tests 110  skipped 0  failed 0
```

## M7. client (done)

```
./gradlew :ktproto-client:test :ktproto-testing:test --rerun
ktproto-client (test)    tests 9  skipped 0  failed 0
TOTAL (all modules so far)   tests 119  skipped 0  failed 0
```

## M8. integration tests (done, login blocked)

```
./gradlew :integration-tests:integrationTest
AuthKeyExchangeIT > keyExchangeOnEveryTestDc() PASSED
AuthKeyExchangeIT > keyExchangeOverEveryTransport() PASSED
AuthKeyExchangeIT > encryptedSessionRpcs() PASSED
ClientIT > configGzipAndPhoneMigration() PASSED
ClientIT > loginMessagesAndFiles() SKIPPED (PHONE_CODE_INVALID from the test server)
```

## M9. android packaging and tree shaking (done)

```
./gradlew :ktproto-android:testDebugUnitTest :ktproto-android:assembleRelease
ktproto-android (testDebugUnitTest)   tests 2  skipped 0  failed 0

./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
scripts/tree-shaking-report.py
top-level api classes: 2589 generated, 76 kept
dex size: release 282,392 bytes, debug (no r8) 11,480,080 bytes
all checks ok
```

## M10. tooling (done)

```
scripts/check-all.sh
coverage TOTAL lines 93.0% (1367/1470)  branches 72.2% (592/820)
tests TOTAL 126  skipped 1 (server-blocked login)  failed 0
```

## M11. proof-of-concept app (done, real login blocked as in M8)

in `../ktproto-poc`

```
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
BUILD SUCCESSFUL
app-debug.apk 43,421,625 bytes, app-debug-androidTest.apk 2,464,956 bytes

./gradlew :app:testDebugUnitTest
RepositoryFlowTest   tests 1  skipped 0  failed 0
ScreensTest          tests 2  skipped 0  failed 0
```

## M12. final review (done)

```
scripts/check-all.sh
BUILD SUCCESSFUL, tree shaking: ok
coverage TOTAL lines 93.0% (1380/1484)  branches 71.9% (598/832)
tests TOTAL 129  skipped 1 (server-blocked login)  failed 0

../ktproto-poc: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
BUILD SUCCESSFUL, RepositoryFlowTest 1/1, ScreensTest 2/2
```

security review in journal 0023, git history of both repositories checked: one identity,
subject-only messages

## M14. update gap recovery (done)

```
./gradlew :ktproto-testing:test :ktproto-client:test :ktproto-android:testDebugUnitTest
ktproto-android (testDebugUnitTest)   tests  3  skipped 0  failed 0
ktproto-client (test)                 tests 25  skipped 0  failed 0   (10 in UpdatesManagerTest)
ktproto-testing (test)                tests  6  skipped 0  failed 0   (3 in FakeUpdatesTest)
TOTAL                                 tests 152 skipped 1  failed 0

./gradlew :ktproto-client:test --tests '*UpdatesManagerTest*' --rerun   (two more runs)
tests 10  skipped 0  failed 0

./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug && scripts/tree-shaking-report.py
top-level api classes: 2589 generated, 76 kept
dex size: release 286,120 bytes, debug (no r8) 11,579,168 bytes
```

```
../ktproto-poc: ./gradlew :app:testSandboxDebugUnitTest
LoginFlowTest 1/1, PasswordFlowTest 1/1, RepositoryFlowTest 2/2 (a message caught up by updates.getDifference)
```

## M15. file uploads (done)

```
./gradlew :ktproto-client:test :ktproto-testing:test :samples:r8-probe:assembleRelease
ktproto-client (test)    tests 29  skipped 0  failed 0   (4 in UploadTest)
ktproto-testing (test)   tests  6  skipped 0  failed 0
scripts/tree-shaking-report.py
top-level api classes: 2589 generated, 76 kept
dex size: release 286,148 bytes
```

## M16. qr code login (done)

```
./gradlew :ktproto-client:test :ktproto-testing:test :ktproto-android:testDebugUnitTest :samples:r8-probe:assembleRelease
ktproto-client (test)                tests 33  skipped 0  failed 0   (4 in QrLoginTest)
ktproto-testing (test)               tests  6  skipped 0  failed 0
ktproto-android (testDebugUnitTest)  tests  3  skipped 0  failed 0
top-level api classes: 2589 generated, 76 kept, release dex 286,508 bytes
```

## M17. publishing (registries ready, journal 0229)

```
./gradlew publishToMavenLocal
BUILD SUCCESSFUL in 2m 33s
~/.m2/repository/cn/ellerotta/ktproto: ktproto-android (aar, sources, pom, module), ktproto-api,
ktproto-client, ktproto-core, ktproto-crypto, ktproto-mtproto, ktproto-session, ktproto-testing,
ktproto-transport (jar, sources, pom, module)

./gradlew -p samples/maven-consumer run
consumer ok: dc 2, user 2234
```

journal 0229, registries, poms, signing, bom:

```
./gradlew publishToMavenLocal -Pversion=0.4.7-publishtest --max-workers=2
BUILD SUCCESSFUL in 6m 21s
ktproto-android (aar), -api, -bom (pom, module), -client, -core, -crypto, -mtproto, -secret, -session, -testing,
-transport: jar or aar, -sources.jar (no comments), -javadoc.jar (dokka), .pom (licence, developer, scm, issues),
.module

/tmp/ktproto-consumer (catalog, platform(ktproto-bom), maven local only for the group): ./gradlew run
consumer ok: ktproto 0.4.7-publishtest-a2bbac6-dirty, layer 229, dc 2, user 2234
```

## M20. documentation site (journal 0229)

```
./gradlew docs --max-workers=2
BUILD SUCCESSFUL in 8m 24s, build/docs-site 189 mb (guides and the api reference of ten modules)

./gradlew :docs-samples:testDebugUnitTest
tests 17 skipped 0 failed 0
```

## full check after M14 to M17 (2026-10-03)

```
scripts/check-all.sh --no-integration
tree shaking: ok
coverage TOTAL lines 90.5% (1978/2186)  branches 68.9% (933/1354)
tests TOTAL 163  skipped 1 (server-blocked login)  failed 0
```

the first run failed in `ktproto-session`: `concurrentCallsAreBatchedAndAnswered` saw 33
executions for 30 calls, `unknownAuthKeyIsFatal` timed out now and then. both fixed (journal
0037); six `--rerun`s of `:ktproto-session:test` passed afterwards

## remote logout, reconnects, peer cache, downloads, salts, pfs (2026-10-04)

journals 0038 to 0047

```
scripts/check-all.sh --no-integration
coverage TOTAL lines 91.6% (2676/2920)  branches 68.2% (1367/2003)
tests TOTAL 206  skipped 0  failed 0

scripts/tree-shaking-report.py
top-level api classes: 2592 generated, 77 kept (+ auth.bindTempAuthKey)
dex size: release 314,976 bytes, debug (no r8) 11,782,112 bytes

./gradlew :integration-tests:integrationTest --rerun
AuthKeyExchangeIT > temporaryKeyIsBound() PASSED
AuthKeyExchangeIT > wrongBindingIsRejected() PASSED
AuthKeyExchangeIT > keyExchangeOnEveryTestDc() PASSED
AuthKeyExchangeIT > keyExchangeOverEveryTransport() PASSED
AuthKeyExchangeIT > encryptedSessionRpcs() PASSED
ClientIT (both) SKIPPED: no api id configured on this machine
```

## audit fixes: session, files, updates (2026-10-04)

journals 0048 to 0060

```
./gradlew build
BUILD SUCCESSFUL; tests TOTAL 233  skipped 2 (integration, from the last run)  failed 0

scripts/check-all.sh --no-integration
tree shaking: ok
coverage TOTAL lines 92.7% (2825/3046)  branches 69.2% (1489/2151)
tests TOTAL 233  failed 0

./gradlew :integration-tests:integrationTest --rerun
AuthKeyExchangeIT > temporaryKeyIsBound() PASSED
AuthKeyExchangeIT > keyExchangeOnEveryTestDc() dc1, dc2, dc3 dh_gen_ok
integration-tests: tests 7  skipped 2 (ClientIT, no api id)  failed 0

cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest :app:assembleSandboxDebug
BUILD SUCCESSFUL in 50s
```

## hardening: logout, key exchange, -404, config, addresses, idle sessions, pfs (2026-10-04)

journals 0062 to 0070

```
scripts/check-all.sh --no-integration
exit 0
tree shaking: ok (build/reports/tree-shaking.md)
coverage TOTAL lines 92.8% (2997/3229)  branches 69.6% (1598/2297)
tests TOTAL 251  skipped 0  failed 0

./gradlew :integration-tests:integrationTest --rerun
AuthKeyExchangeIT: 6 PASSED, among them temporaryKeyIsRenewedAheadOnAnotherConnection()
ClientIT > configGzipAndPhoneMigration() SKIPPED, loginMessagesAndFiles() SKIPPED (no api id)
BUILD SUCCESSFUL in 28s

cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest :app:assembleSandboxDebug
BUILD SUCCESSFUL in 43s
```

## channel polling, push notifications, version 0.2.0 (2026-10-04)

journals 0072 to 0075

```
scripts/check-all.sh --no-integration
exit 0
tree shaking: ok (build/reports/tree-shaking.md)
top-level api classes: 2592 generated, 77 kept
dex size: release 325,052 bytes, debug (no r8) 11,861,848 bytes
coverage TOTAL lines 92.8% (3157/3401)  branches 69.8% (1716/2460)
tests TOTAL 271  skipped 2 (integration, ClientIT)  failed 0
(build-logic 18, ktproto-client 108, ktproto-core 19, ktproto-session 52, ktproto-crypto 22)

./gradlew :integration-tests:integrationTest --rerun
AuthKeyExchangeIT: 6 PASSED
ClientIT > configGzipAndPhoneMigration() SKIPPED, loginMessagesAndFiles() SKIPPED (no api id)
BUILD SUCCESSFUL in 29s

scripts/check-published.sh
exit 0
consumer ok: ktproto 0.2.0-009403a, layer 225, dc 2, user 2234

cd ../ktproto-poc && ./gradlew :app:testSandboxDebugUnitTest --rerun :core:ui:testDebugUnitTest --rerun :app:assembleSandboxDebug :app:assembleProdDebug
BUILD SUCCESSFUL in 50s
app tests 9 failed 0 (PushFlowTest, LoginFlowTest with the library row), core ui tests 30 failed 0
```

not checked: a real fcm push (no device, no firebase project here)

## M18. secret chats

schema (journal 0134):

```
./gradlew :build-logic:test :ktproto-secret:test :ktproto-api:test --tests '*HiddenFieldsTest*'
BUILD SUCCESSFUL in 1m 29s
build-logic tests 21 failed 0, ktproto-secret 6/0, ktproto-api (HiddenFieldsTest) 4/0
tl-generation (secret.tl, layer 144): constructors generated: 81 of 82, skipped: none
```

crypto (journal 0135):

```
./gradlew :ktproto-crypto:test
BUILD SUCCESSFUL in 1m 29s
ktproto-crypto tests 39 failed 0 (SecretChatCryptoTest 12)
```

state machine, storage, updates, fake server (journal 0136):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-android:compileDebugKotlin
BUILD SUCCESSFUL in 34s
SecretChatsTest tests 10 failed 0, SecretChatStorageTest 5/0

./gradlew :ktproto-testing:test :ktproto-client:test
BUILD SUCCESSFUL in 2m 2s
ktproto-testing tests 12 failed 0, ktproto-client 164/0
```

files (journal 0137):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-testing:test
BUILD SUCCESSFUL in 39s
SecretFilesTest tests 4 failed 0, SecretChatsTest 10/0, SecretChatStorageTest 5/0
```

re-keying (journal 0138):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*'
BUILD SUCCESSFUL in 16s
SecretRekeyTest tests 3 failed 0, SecretChatsTest 10/0, SecretFilesTest 4/0, SecretChatStorageTest 5/0
```

simulated peer (journal 0139):

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.secret.*' :ktproto-testing:test
BUILD SUCCESSFUL in 21s
FakeSecretPeerTest tests 4 failed 0, SecretChatsTest 10/0, SecretFilesTest 4/0, SecretRekeyTest 3/0, SecretChatStorageTest 5/0, ktproto-testing 12/0
```

full check (journal 0140):

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 7s
./gradlew build :koverXmlReport :koverHtmlReport :koverVerify :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
BUILD SUCCESSFUL in 4m 20s
tree shaking: ok, secret chat schema classes kept by r8: 0, release dex 343,524 bytes
coverage TOTAL lines 93.5% (4906/5248) branches 72.8% (3288/4517)
tests TOTAL 408 skipped 0 failed 0
```

## M19. layer 236 (journal 0238)

```
./gradlew :build-logic:test build --continue
BUILD SUCCESSFUL in 12m 41s
tl-generation (api.tl, layer 236): constructors generated: 1788 of 1791, functions 908 of 908, skipped: none
build-logic 36/0, docs-samples 17/0, ktproto-android 9/0, ktproto-api 24/0, ktproto-client 331/0, ktproto-core 36/0,
ktproto-crypto 45/0, ktproto-mtproto 10/0, ktproto-secret 7/0, ktproto-session 113/0, ktproto-testing 12/0,
ktproto-transport 33/0, TOTAL tests 673 skipped 0 failed 0
```

## earlier layers' constructors in stored bytes (journal 0253)

```
./gradlew -p build-logic test --tests '*KotlinGeneratorTest*' --tests '*TlParserTest*'
BUILD SUCCESSFUL in 8s
KotlinGeneratorTest 20/0, TlParserTest 9/0
./gradlew :ktproto-api:test --tests '*LegacyConstructorTest*' --tests '*ApiSchemaTest*' --tests '*SchemaWireFormatTest*' --tests '*UnknownConstructorTest*'
BUILD SUCCESSFUL in 1m 33s
TL api.tl: 1788 constructors, 908 functions, 0 skipped
LegacyConstructorTest 4/0, ApiSchemaTest 7/0, SchemaWireFormatTest 1/0, UnknownConstructorTest 6/0
```

## reads without a hop, mulmod by multiply high (journal 0263)

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-fixes :ktproto-transport:test :ktproto-crypto:test :ktproto-session:test --continue
BUILD SUCCESSFUL in 2m 14s
ktproto-transport 42/0, ktproto-crypto 47/0, ktproto-session 119/0
```

## aes, whole messages and pbkdf2 in native code (journal 0262)

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-native :ktproto-crypto:test :ktproto-mtproto:test :ktproto-secret:test :ktproto-transport:test :ktproto-session:test :ktproto-testing:test :ktproto-client:test :ktproto-android:testDebugUnitTest :ktproto-android:assembleDebug :docs-samples:testDebugUnitTest --continue
BUILD SUCCESSFUL in 11m 13s
ktproto-crypto 51/0, ktproto-mtproto 10/0, ktproto-secret 7/0, ktproto-transport 42/0, ktproto-session 121/0, ktproto-testing 13/0, ktproto-client 355/0, ktproto-android 9/0, docs-samples 17/0
cargo test --release --locked: 9 passed
```
