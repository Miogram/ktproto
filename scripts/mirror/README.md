# ktproto

a pure kotlin implementation of telegram's [mtproto 2.0](https://core.telegram.org/mtproto) for
android and the jvm, built to be tree-shakeable. this repository receives one commit per release;
this one is @VERSION@, layer @LAYER@ of the telegram api.

- a tl runtime and classes generated from the current schema, with no constructor registry and no
  reflection, so r8 keeps only what an app calls
- auth key exchange with every check of telegram's security guidelines, perfect forward secrecy
  with temporary keys
- the encrypted mtproto 2.0 session: salts, acks, containers, re-sends, pings and reconnects over
  obfuscated tcp transports
- `TelegramClient`: coroutine calls, dc migration, flood waits, session storage, gap-free updates,
  a peer cache, file uploads and downloads, qr login, push notifications and secret chats
- `ktproto-android`: device config, keystore encrypted storage and a network watcher
- `ktproto-testing`: fake telegram data centers in the test process, for offline tests of an app

## documentation

guides and the api reference: @DOCS_URL@ (the site is not live yet; `./gradlew docs` builds it
into `build/docs-site`, which needs node and npm)

## install

the artifacts live under the group `cn.ellerotta.ktproto` in two maven registries that need a
token to read: the maintainers' forgejo registry (on their own network for now; ask for its
address, `<forgejo>` below) and `https://maven.pkg.github.com/Miogram/ktproto`. declare one of them for ktproto's group only,
with the token in `~/.gradle/gradle.properties` (`ktprotoUsername`, `ktprotoPassword`):

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository {
                maven("<forgejo>/api/packages/Miogram/maven") {
                    name = "ktproto"
                    credentials(PasswordCredentials::class)
                }
            }
            filter { includeGroup("cn.ellerotta.ktproto") }
        }
        google()
        mavenCentral()
    }
}
```

then depend on the bom and the modules you use:

```kotlin
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-android") // ktproto-client on the jvm
    testImplementation("cn.ellerotta.ktproto:ktproto-testing")
}
```

the installation guide on the documentation site covers the github registry, version catalogs
and the tokens in detail.

## modules

| module | content |
|---|---|
| `ktproto-core` | tl reader and writer, `TlObject`, `TlFunction`, gzip |
| `ktproto-crypto` | aes-ige, aes-ctr, rsa_pad, pq factorization, dh checks, key derivation, srp, secret chat encryption |
| `ktproto-transport` | abridged, intermediate and padded intermediate transports over tcp, obfuscation, mtproxy |
| `ktproto-mtproto` | classes generated from the mtproto service schema |
| `ktproto-api` | classes generated from the telegram api schema |
| `ktproto-secret` | classes generated from the end-to-end schema of secret chats |
| `ktproto-session` | auth key exchange, the encrypted session, perfect forward secrecy |
| `ktproto-client` | `TelegramClient`, storage, updates, peer cache, file transfers, secret chats |
| `ktproto-android` | the android library on top of the client |
| `ktproto-testing` | the fake telegram cluster and test fixtures |
| `ktproto-bom` | one version for every module |

## building

requirements: jdk 17 and the android sdk with platform 37 (`sdk.dir` in `local.properties` or
`ANDROID_HOME`).

```sh
./gradlew build
```

builds every module and runs the offline unit tests. the integration tests talk to telegram's
test servers and need an api id and hash from https://my.telegram.org, in `TELEGRAM_API_ID` and
`TELEGRAM_API_HASH` or as `telegram.apiId` and `telegram.apiHash` in `local.properties`:

```sh
./gradlew :integration-tests:integrationTest
```

## licence

GNU General Public License version 3 only, see `LICENSE`. third-party material is listed in
`NOTICE`.
