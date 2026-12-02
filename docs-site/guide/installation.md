# installation

ktproto is a set of maven artifacts under the group `cn.ellerotta.ktproto`, all released together with one version (@VERSION@). an app usually depends on one of them, `ktproto-android` or `ktproto-client`, and gets the rest transitively; the bom keeps any module you add later on the same version.

## requirements

| needs | version |
|---|---|
| java | 17 or newer (the artifacts are jvm 17 bytecode) |
| android | minSdk 31, the `ktproto-android` aar |
| kotlin | built with kotlin 2.4; use 2.4 or newer in the app |
| dependencies | kotlin stdlib and kotlinx-coroutines-core, nothing else |

## modules

| artifact | for |
|---|---|
| `ktproto-android` | android apps: everything in `ktproto-client` plus device config, keystore encrypted storage and a network watcher |
| `ktproto-client` | jvm apps and services: `TelegramClient`, storage, updates, peers, files, secret chats |
| `ktproto-testing` | your tests: fake telegram data centers on loopback ([testing](/guide/testing)) |
| `ktproto-bom` | the platform that aligns every module's version |
| `ktproto-api`, `ktproto-session`, `ktproto-secret`, `ktproto-mtproto`, `ktproto-transport`, `ktproto-crypto`, `ktproto-core` | the layers below the client; they come transitively and are rarely declared on their own ([architecture](/guide/architecture)) |

every module ships its classes, a sources jar, a javadoc jar with the [api reference](/api/index.html), a pom and gradle module metadata.

## repositories

the source repository is private for now, so the artifacts live in two registries that need a token to read. pick one; the forgejo registry is on the maintainers' own network for now, so ask them for its address (below: `<forgejo>`).

| registry | url | token |
|---|---|---|
| forgejo | `<forgejo>/api/packages/Miogram/maven` | a forgejo access token with the `read:package` scope |
| github packages | `https://maven.pkg.github.com/Miogram/ktproto` | a github personal access token (classic) with `read:packages`, from an account with access to the repository |

declare the repository in `settings.gradle.kts`, only for ktproto's group, so nothing else is looked up there and no other repository can serve a `cn.ellerotta.ktproto` artifact:

::: code-group

```kotlin [forgejo]
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository {
                maven("<forgejo>/api/packages/Miogram/maven") {
                    name = "ktproto"
                    isAllowInsecureProtocol = true   // only while the registry is served over plain http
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

```kotlin [github packages]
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

:::

`credentials(PasswordCredentials::class)` makes gradle read the properties `ktprotoUsername` and `ktprotoPassword` (the repository's `name` plus `Username` and `Password`). keep them out of the project, in `~/.gradle/gradle.properties`:

```properties
ktprotoUsername=your-user
ktprotoPassword=your-token
```

or, on ci, as environment variables: `ORG_GRADLE_PROJECT_ktprotoUsername` and `ORG_GRADLE_PROJECT_ktprotoPassword`. a build that resolves ktproto without them fails with a message that names the missing property.

::: warning never commit a token
a token in `gradle.properties` of the project, in `settings.gradle.kts` or in a ci log gives everyone who reads it access to the registry. the user's `~/.gradle/gradle.properties` and ci secrets are the places for it
:::

## dependencies

::: code-group

```kotlin [build.gradle.kts]
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-android")
    testImplementation("cn.ellerotta.ktproto:ktproto-testing")
}
```

```kotlin [jvm]
dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@"))
    implementation("cn.ellerotta.ktproto:ktproto-client")
    testImplementation("cn.ellerotta.ktproto:ktproto-testing")
}
```

```groovy [build.gradle]
dependencies {
    implementation platform("cn.ellerotta.ktproto:ktproto-bom:@VERSION@")
    implementation "cn.ellerotta.ktproto:ktproto-android"
    testImplementation "cn.ellerotta.ktproto:ktproto-testing"
}
```

:::

### version catalog

```toml
# gradle/libs.versions.toml
[versions]
ktproto = "@VERSION@"

[libraries]
ktproto-bom = { module = "cn.ellerotta.ktproto:ktproto-bom", version.ref = "ktproto" }
ktproto-android = { module = "cn.ellerotta.ktproto:ktproto-android" }
ktproto-client = { module = "cn.ellerotta.ktproto:ktproto-client" }
ktproto-testing = { module = "cn.ellerotta.ktproto:ktproto-testing" }
```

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

## building from source

with the source checked out next to the app, an included build replaces the artifacts and changes to ktproto show up in the app at once:

```kotlin
// settings.gradle.kts of the app
includeBuild("../ktproto")
```

the same coordinates then resolve to the projects of the included build. `./gradlew publishToMavenLocal` in ktproto puts every artifact into `~/.m2`; add `mavenLocal()` in an `exclusiveContent` block like above to use them.

## if the repository goes public

two more ways open up, without tokens. neither works while the repository is private.

- **maven central**: the artifacts would come from `mavenCentral()` with no repository block at all. the poms, sources, javadoc jars and signatures are already what central asks for; [publishing](/guide/publishing#maven-central) has the steps. the group may change then, so check this page for the coordinates.
- **jitpack**: builds a git tag on request. with `maven("https://jitpack.io")` in the repositories (limited to `com.github.Miogram` by an `exclusiveContent` filter), the modules resolve as `com.github.Miogram.ktproto:ktproto-client:v@VERSION@`, or all of them at once as `com.github.Miogram:ktproto:v@VERSION@`.
