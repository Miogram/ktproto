# installation

ktproto is a set of maven artifacts under the group `cn.ellerotta.ktproto`, all released together with one version (@VERSION@), for android apps. an app depends on `ktproto-android` and gets the rest transitively; the bom keeps any module you add later on the same version.

## requirements

| needs | version |
|---|---|
| android | minSdk 31, the `ktproto-android` aar; arm64-v8a, armeabi-v7a, x86_64 or x86 |
| java | 17 or newer to build (the classes are java 17 bytecode) |
| kotlin | built with kotlin 2.4; use 2.4 or newer in the app |
| dependencies | kotlin stdlib and kotlinx-coroutines-core, nothing else |

aes-ige, aes-ctr, the encryption of whole messages and pbkdf2 run in native code: `libktproto.so`, a small rust library built from the rustcrypto crates, which `ktproto-android` carries for the four abis. android loads it when the first `TelegramClient` is made; an app without it (one that left out `ktproto-android`, or packs only other abis) fails right there with an `UnsatisfiedLinkError` that names the library. there is no build of it for a desktop jvm in any artifact, so ktproto runs on android only; jvm unit tests load a build for the machine they run on ([testing](/guide/testing#the-native-library-in-jvm-tests)).

## modules

| artifact | for |
|---|---|
| `ktproto-android` | android apps: everything in `ktproto-client` plus the native crypto library, device config, keystore encrypted storage and a network watcher |
| `ktproto-client` | `TelegramClient`, storage, updates, peers, files, secret chats; it comes with `ktproto-android` |
| `ktproto-testing` | your tests: fake telegram data centers on loopback ([testing](/guide/testing)) |
| `ktproto-bom` | the platform that aligns every module's version |
| `ktproto-api`, `ktproto-session`, `ktproto-secret`, `ktproto-mtproto`, `ktproto-transport`, `ktproto-crypto`, `ktproto-core` | the layers below the client; they come transitively and are rarely declared on their own ([architecture](/guide/architecture)) |

every module ships its classes (`ktproto-android` also its native library), a sources jar, a javadoc jar with the [api reference](/api/index.html), a pom and gradle module metadata.

## repositories

ktproto is open source on [github](https://github.com/Miogram/ktproto). there are four ways to get it, from the simplest:

| | coordinates | account or token |
|---|---|---|
| [jitpack](#jitpack) | `com.github.Miogram.ktproto:<module>:v@VERSION@` | none |
| [github packages](#github-packages) | `cn.ellerotta.ktproto:<module>:@VERSION@` | a github token with `read:packages` |
| maven central | not yet | |
| [from source](#from-source) | `cn.ellerotta.ktproto:<module>` from an included build | none |

### jitpack

[jitpack](https://jitpack.io/#Miogram/ktproto) builds a tag (or a commit) of the github repository the first time someone asks for it and serves the result, so there is nothing to sign up for. it publishes ktproto under its own group, `com.github.Miogram.ktproto`, with the tag as the version. declare it for that group only, so nothing else is looked up there:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.Miogram.ktproto") }
        }
        google()
        mavenCentral()
    }
}
```

the first request for a new tag waits while jitpack builds it (a few minutes; the [build log](https://jitpack.io/#Miogram/ktproto) shows the progress), later ones come from its cache. a commit hash works as the version too, for something not tagged yet.

### github packages

every release is also on github packages. github asks for a token there even for public packages: a personal access token (classic) with the `read:packages` scope, from any github account.

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository {
                maven("https://maven.pkg.github.com/Miogram/ktproto") {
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

`credentials(PasswordCredentials::class)` makes gradle read the properties `ktprotoUsername` (your github user) and `ktprotoPassword` (the token): the repository's `name` plus `Username` and `Password`. keep them out of the project, in `~/.gradle/gradle.properties`:

```properties
ktprotoUsername=your-github-user
ktprotoPassword=your-token
```

or, on ci, as environment variables: `ORG_GRADLE_PROJECT_ktprotoUsername` and `ORG_GRADLE_PROJECT_ktprotoPassword` (in a github actions workflow, `github.actor` and `GITHUB_TOKEN` with `packages: read`). a build that resolves ktproto without them fails with a message that names the missing property.

::: warning never commit a token
a token in the project's `gradle.properties`, in `settings.gradle.kts` or in a ci log is readable by everyone who reads them. the user's `~/.gradle/gradle.properties` and ci secrets are the places for it
:::

### from source

with the source checked out next to the app, an included build replaces the artifacts and changes to ktproto show up in the app at once. building from source needs rust (rustup, with `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android`) and the android ndk 29.0.14206865; gradle finds cargo through `-Pcargo`, `$CARGO` or `~/.cargo/bin/cargo`:

```kotlin
// settings.gradle.kts of the app
includeBuild("../ktproto")
```

the `cn.ellerotta.ktproto` coordinates then resolve to the projects of the included build, with or without a version. `./gradlew publishToMavenLocal` in ktproto puts every artifact into `~/.m2` instead; add `mavenLocal()` in an `exclusiveContent` block for `cn.ellerotta.ktproto` to use them.

## dependencies

the bom gives every module the same version, so the modules themselves need none. the group and the version depend on the repository:

::: code-group

```kotlin [jitpack]
dependencies {
    implementation(platform("com.github.Miogram.ktproto:ktproto-bom:v@VERSION@"))
    implementation("com.github.Miogram.ktproto:ktproto-android")
    testImplementation("com.github.Miogram.ktproto:ktproto-testing")
}
```

```kotlin [github packages, from source]
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-android")
    testImplementation("cn.ellerotta.ktproto:ktproto-testing")
}
```

```groovy [build.gradle (jitpack)]
dependencies {
    implementation platform("com.github.Miogram.ktproto:ktproto-bom:v@VERSION@")
    implementation "com.github.Miogram.ktproto:ktproto-android"
    testImplementation "com.github.Miogram.ktproto:ktproto-testing"
}
```

:::

### version catalog

::: code-group

```toml [jitpack]
# gradle/libs.versions.toml
[versions]
ktproto = "v@VERSION@"

[libraries]
ktproto-bom = { module = "com.github.Miogram.ktproto:ktproto-bom", version.ref = "ktproto" }
ktproto-android = { module = "com.github.Miogram.ktproto:ktproto-android" }
ktproto-client = { module = "com.github.Miogram.ktproto:ktproto-client" }
ktproto-testing = { module = "com.github.Miogram.ktproto:ktproto-testing" }
```

```toml [github packages, from source]
# gradle/libs.versions.toml
[versions]
ktproto = "@VERSION@"

[libraries]
ktproto-bom = { module = "cn.ellerotta.ktproto:ktproto-bom", version.ref = "ktproto" }
ktproto-android = { module = "cn.ellerotta.ktproto:ktproto-android" }
ktproto-client = { module = "cn.ellerotta.ktproto:ktproto-client" }
ktproto-testing = { module = "cn.ellerotta.ktproto:ktproto-testing" }
```

:::

```kotlin
dependencies {
    implementation(platform(libs.ktproto.bom))
    implementation(libs.ktproto.android)
    testImplementation(libs.ktproto.testing)
}
```

the libraries without a version take theirs from the bom. a test source set needs the platform as well when it adds a module the main one does not have; `testImplementation(platform(libs.ktproto.bom))` does it.

## at runtime

`KtprotoVersion.NAME` (in `ktproto-core`) is the version with the commit it was built from, for example `@VERSION@-1a2b3c4`, and `cn.ellerotta.ktproto.api.LAYER` the tl layer (@LAYER@). log both with a bug report.
