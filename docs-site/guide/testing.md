# testing with the fake server

`ktproto-testing` is an in-process fake of telegram's data centers, published for your own tests. a real `TelegramClient` connects to it over loopback tcp, runs the real key exchange and encryption, logs in with test numbers and gets updates, files and secret chats back, all offline and in about a second. so a test of your app's login screen, message list or upload code runs the same library code as production, without an account, a network or flaky timing.

## add the dependency

`ktproto-testing` is a plain jvm jar. add it to the test source set, with the bom so it gets the same version as the client:

```kotlin
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-android")

    testImplementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    testImplementation("cn.ellerotta.ktproto:ktproto-testing")
}
```

on android it runs in local unit tests (`src/test`), no device or emulator needed. it is never meant for the app itself.

## the native library in jvm tests

the client encrypts with `libktproto`, the native library `ktproto-android` ships for the phone's abis. a local unit test runs on the jvm of your machine, so it needs a build of that library for the machine, which no artifact contains: build it from the source of the same ktproto version and name it with the system property `ktproto.native.library`. with ktproto as an included build (`includeBuild("../ktproto")`), its task `:ktproto-crypto:cargoHost` builds it (rust through rustup, cargo found like in the [installation](/guide/installation#from-source)):

```kotlin
// build.gradle.kts of the module whose tests use ktproto-testing
val ktproto = gradle.includedBuild("ktproto")
val nativeLibrary = ktproto.projectDir.resolve("ktproto-crypto/build/rustHost/" + System.mapLibraryName("ktproto"))
tasks.withType<Test>().configureEach {
    dependsOn(ktproto.task(":ktproto-crypto:cargoHost"))
    systemProperty("ktproto.native.library", nativeLibrary.path)
}
```

without an included build, `cargo build --release --locked` in `ktproto-crypto/src/main/rust` of the checked out tag puts it into `target/release`. a test that makes a client without the property fails with an `UnsatisfiedLinkError` that says so. robolectric's sandboxes, which load the classes once per sandbox, are fine: each load takes its own copy of the library.

## a first test

a `FakeCluster` starts two fake dcs (more with `dcCount`) on free loopback ports. point a `ClientConfig` at them and trust the fake's rsa key:

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-config{kotlin}

then log in like a real app would. phone numbers `99966XYYYY` are test accounts on dc X, and their code is X five times: `9996621234` lives on dc 2 and logs in with `22222`. a number of the other dc gets `PHONE_MIGRATE_X` first, which the client follows, just like on telegram's [test servers](https://core.telegram.org/api/auth#test-accounts):

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-setup{kotlin}

`FakeCluster` is `AutoCloseable`; close it after each test (or use `use { }`) to free the ports.

::: tip real time, not virtual time
the fake runs on real sockets, so use `runBlocking` with a `withTimeout`, not `runTest`: the virtual clock of `runTest` would skip the client's timeouts while the network still takes real time.
:::

## what the fake answers

out of the box the cluster handles what a client needs to get going:

- the login: `auth.sendCode`, `auth.signIn`, two-step verification, qr code login, logout, authorization export and import between dcs
- updates: `updates.getState`, `updates.getDifference`, channel differences, `messages.sendMessage`, `messages.getHistory`, `messages.getDialogs`
- files: uploads in parts and one document (`FakeCluster.FILE_ID`, its bytes in `fileBytes`) stored on one dc, with `FILE_MIGRATE_X` from the others, file references and an optional cdn
- secret chats between accounts of the cluster, or with a simulated peer
- push device registration

any other method answers `400 METHOD_NOT_IMPLEMENTED_IN_FAKE_SERVER`.

## answer your own methods

every fake dc has an `rpc` table keyed by the method's constructor number. register a handler for what your code calls; it decodes the request with the generated class and returns a result or an error:

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-rpc{kotlin}

a handler replaces the built-in one for that method, so a test can also turn any call into an error: `FakeAnswer.Error(420, "FLOOD_WAIT_30")` to check a flood wait screen, `FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")` for a forced logout. `rpc.handler(constructorId)` returns the current handler, to wrap it. handlers run on the fake's own coroutines; inside one, `server`, `authKeyId` and `sessionId` tell which dc and which client sent the call.

## push updates

`cluster.updates` is the account's update box. `message(fromId, text)` adds a private message from a user and pushes it to connected clients; with `push = false` the message is only stored, which makes a gap the client has to fill with `updates.getDifference`. so a test can check that nothing gets lost:

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-push{kotlin}

there are more of these: `channelMessage`, `groupMessage`, `editMessage`, `deleteMessages`, `channelTooLong`, `tooLong` (a `differenceTooLong`, so the app sees `Resync`), and `push(updates)` to send any `Updates` object as it is, duplicates and odd orders included. `user(id)` and `channel(id)` give the users and channels the fake hands out, with the access hashes it accepts. what the client asked for is counted too: `stateRequests`, `differenceRequests` and `channelDifferenceRequests`, with when each came in `differenceTimes` and `channelDifferenceTimes`.

to take the network away from a client, `cluster.cut()` drops every connection and refuses new ones (a connect fails) until `cluster.restore()`; calls made meanwhile wait and go out once it is back.

## two-step verification

a cluster created with a `password` answers `SESSION_PASSWORD_NEEDED` to every sign in and checks the [srp](https://core.telegram.org/api/srp) proof of `checkPassword` like telegram does:

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-password{kotlin}

## secret chats

secret chats need someone on the other side. log in a second client with another test number, or let the fake play that part: `cluster.secretChats.peer(userId)` is a simulated account without a connection that requests, accepts, sends and reads like a telegram app would, with real end-to-end encryption:

<<< @/../docs-samples/src/test/kotlin/cn/ellerotta/ktproto/samples/TestingGuideTest.kt#testing-secret{kotlin}

the peer also sends files (`sendFile`, then `downloadFile` to check what your app sent), service actions such as a ttl change, typing and read receipts, renews the key (`rekey`) and can skip messages to make a gap. `next()` waits for the next message your app sent it.

## files

the stored document downloads with `InputDocumentFileLocation(FakeCluster.FILE_ID, …)` from dc `fileDcId`. for uploads, `cluster.uploadedFile(fileId, parts)` returns what arrived, so a test can compare bytes. failures are a field away:

| field | effect |
|---|---|
| `failUploadPartsOnce`, `failDownloadOffsetsOnce` | the part fails once with a server error, which the client retries |
| `uploadPartErrors`, `downloadPartErrors` | queued errors per part, e.g. a 400 that ends the transfer |
| `downloadPartDelayMillis`, `slowDownloadOffsets` | slow parts |
| `heldDownloadOffsets` | a part waits on the server until its deferred completes, e.g. until the test let the reference expire |
| `expireFileReference()` | downloads with the old reference get `FILE_REFERENCE_EXPIRED`; the new one is `fileReference` |
| `enableCdn()` | popular file redirects to a fake cdn dc |
| `heldOffsets` of the `FakeCdn` from `enableCdn()` | a cdn part waits until its deferred completes, then goes on with the file token of that moment |

## more knobs

each `FakeTelegramServer` (from `cluster.dc(id)`) can also move its media address, shift its clock, flood the key exchange, and counts what it saw (`executions`, `connectionsAccepted()` with each accept's time in `acceptTimes`, `events`) for assertions. `cluster.revokeAuthorization(userId)` ends a login from "another device". the [api reference](/api/ktproto-testing/index.html) lists all of them.
