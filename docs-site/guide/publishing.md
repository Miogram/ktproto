# publishing and releases

how a ktproto release is built, signed and published, for maintainers. every repository is configured in the build; credentials always come from gradle properties or environment variables, never from a file in the repository.

## what a release contains

`./gradlew publishToMavenLocal` builds every artifact into `~/.m2/repository/cn/ellerotta/ktproto/`:

| module | packaging | extra artifacts |
|---|---|---|
| `ktproto-core` … `ktproto-client`, `ktproto-testing` | jar | `-sources.jar` (without comments), `-javadoc.jar` (the dokka html of the module), `.pom`, `.module` |
| `ktproto-android` | aar (release variant) | the same |
| `ktproto-bom` | pom only (a java platform) | `.module` |

the version is `version` in `gradle.properties`, the only place it lives. a pom has the name, description, url, licence (gnu gpl v3.0 only), developer, scm and issue tracker, all from `POM_*` in `gradle.properties`. dependencies between modules are `api` where their types appear in the public api (the client exposes the session, the api schema and coroutines) and `implementation` where they do not (the transport's use of the crypto module), so an app's compile classpath holds only what it can call.

## repositories

| name | task | url | credentials |
|---|---|---|---|
| maven local | `publishToMavenLocal` | `~/.m2/repository` | none |
| staging | `publishAllPublicationsToStagingRepository` | `build/maven-repo` (or `-Pktproto.staging.dir=…`) | none |
| github packages | `publishAllPublicationsToGithubPackagesRepository` | `https://maven.pkg.github.com/Miogram/ktproto` | `githubPackagesUsername`, `githubPackagesPassword` (`GITHUB_TOKEN` in a workflow, else a token with `write:packages`) |
| maven central | `publishToMavenCentral` | the central portal, only with `ktproto.public=true` | `mavenCentralUsername`, `mavenCentralPassword` (a portal user token) |

a property can come from `~/.gradle/gradle.properties`, from `-P` on the command line or from the environment as `ORG_GRADLE_PROJECT_<name>`:

```sh
ORG_GRADLE_PROJECT_githubPackagesUsername=… ORG_GRADLE_PROJECT_githubPackagesPassword=… \
  ./gradlew publishAllPublicationsToGithubPackagesRepository
```

a maintainer's own registry is one property away: `ktproto.forgejo.url` (in `~/.gradle/gradle.properties` or `ORG_GRADLE_PROJECT_ktproto.forgejo.url`, never in the repository) adds the repository `forgejo`, `publishAllPublicationsToForgejoRepository` with `forgejoUsername` and `forgejoPassword`; plain http is allowed for it alone

the staging repository is a plain directory in maven layout: copy it next to a project that should build with prebuilt artifacts and point a `maven(uri("…"))` repository at it.

## signing

every publication is signed when a key is given, and only then, so local builds stay unsigned:

| property | |
|---|---|
| `signingInMemoryKey` | the ascii-armoured secret key: `gpg --export-secret-keys --armor <id>` without the first line and the last two, line breaks removed |
| `signingInMemoryKeyId` | optional, the short key id |
| `signingInMemoryKeyPassword` | the key's passphrase, if it has one |

with a key each artifact gets an `.asc` next to it. maven central requires them; the other registries accept them.

## the release workflow

`.github/workflows/publish.yml` runs for a pushed tag `v*`:

1. checks that the tag is `v` plus `version` from `gradle.properties` and that `CHANGELOG.md` has a `## [x.y.z]` section
2. runs `scripts/check-all.sh --no-integration` (every test, the coverage bound and the tree-shaking proof)
3. publishes to github packages, signed if the `SIGNING_KEY` secret exists
4. publishes to maven central when `ktproto.public=true` and the `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` and `SIGNING_KEY` secrets exist, else says why it skipped
5. creates the github release with the changelog section of the version and an install snippet

every step is plain shell, since the organisation allows no third-party actions. secrets it reads: `SIGNING_KEY`, `SIGNING_KEY_ID`, `SIGNING_KEY_PASSWORD`, `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`; `GITHUB_TOKEN` comes with the run.

a release, step by step:

1. set `version` in `gradle.properties`
2. in `CHANGELOG.md` rename `## [Unreleased]` to `## [x.y.z] - yyyy-mm-dd` and start a new empty `## [Unreleased]`
3. commit, then `git tag vx.y.z` and push the tag

## maven central

not yet. central takes only open source with a licence, sources, javadoc and signatures; the build already produces all of it, what is left is the account and the namespace.

1. keep the `LICENSE` (gnu gpl v3.0) at the root of the repository
2. **sign in at [central.sonatype.com](https://central.sonatype.com)** and register a namespace. central verifies that the publisher owns it, and the group of every artifact must start with it:

   | namespace | how central verifies it | group |
   |---|---|---|
   | `cn.ellerotta` | a dns txt record on the domain `ellerotta.cn` | stays `cn.ellerotta.ktproto` |
   | `am.miogr` | a dns txt record on `miogr.am` | `am.miogr.ktproto` |
   | `io.github.miogram` | a temporary public repository named after the verification key in the `Miogram` github organisation | `io.github.miogram.ktproto` |

   a different group changes only the maven coordinates (`group` in `gradle.properties`); the kotlin packages stay `cn.ellerotta.ktproto`. announce it in the changelog, since apps change their dependency lines
3. **generate a user token** in the portal (account, generate user token) and a gpg key for signing; publish the public key to `keys.openpgp.org`
4. **add the secrets** `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` (the token's two halves), `SIGNING_KEY`, `SIGNING_KEY_ID`, `SIGNING_KEY_PASSWORD` to the repository
5. **set `ktproto.public=true`** in `gradle.properties`. that one property turns on the central publication; the next tag goes to central as a deployment that waits in the portal until it is published there (automatic publishing would be `mavenCentralAutomaticPublishing=true`)

to try it without the portal, `./gradlew publishToMavenLocal -PsigningInMemoryKey=…` shows the signed artifacts exactly as central would get them.

## jitpack

jitpack builds a tag (or a commit) of the public github repository on the first request, with no account and no secrets, following `jitpack.yml` at the root: jdk 17, `platforms;android-37.0` through the image's android cli, then `./gradlew publishToMavenLocal` with `-Pktproto.compileSdk` set to the newest platform the image has (37 when the install worked; the aar's minSdk stays 31 either way). on jitpack (the `JITPACK` environment variable) the build names its artifacts the way jitpack serves a multi-module repository, `com.github.Miogram.ktproto:<module>:<tag>` (from `GROUP`, `ARTIFACT` and `VERSION`), so the poms, the gradle module metadata and the bom point at each other there too; it leaves the javadoc jars empty (the api reference is on this site) to stay within jitpack's time limit, and publishes plain sources when the image has no `python3`.

try it locally as jitpack would run it:

```sh
GRADLE_USER_HOME=$(mktemp -d) JITPACK=true GROUP=com.github.Miogram ARTIFACT=ktproto VERSION=v1.2.3 \
  ./gradlew publishToMavenLocal --no-configuration-cache -Pktproto.compileSdk=36
ls ~/.m2/repository/com/github/Miogram/ktproto/
```

the empty gradle home is the point: jitpack starts without a cache, so it fetches metadata (such as a bom's `.module`) that a warm cache never asks for, and dependency verification fails on any of it missing from `gradle/verification-metadata.xml`.

a release tag shows up at `https://jitpack.io/#Miogram/ktproto`; `https://jitpack.io/com/github/Miogram/ktproto/<tag>/build.log` is the log of its build.

## the documentation site

```sh
./gradlew docs
```

builds this site into `build/docs-site`: the guides in `docs-site/` rendered by vitepress, and the dokka api reference of every module under `/api/`. the code in the guides is imported from the `docs-samples` module, which `./gradlew build` compiles and tests, so a sample that stops compiling or working fails the build.

the generator and its dependencies are pinned with hashes in `docs-site/package-lock.json`; the task installs exactly those (`npm ci`) and needs node 20 or newer. offline, once npm's cache has them and gradle's cache has dokka:

```sh
./gradlew docs --offline -Pktproto.docs.offline=true
```

(`ktproto.docs.offline` keeps dokka from fetching the package lists of the jdk, kotlin and coroutines docs, so those links are left out.)

### serving it

the output is static files. with `cleanUrls`, a page `guide/files` lives in `guide/files.html`, so the server tries the `.html` file:

```nginx
server {
    listen 443 ssl;
    http2 on;
    server_name ktproto.miogr.am;

    root /srv/ktproto-docs;
    index index.html;

    location / {
        try_files $uri $uri.html $uri/ =404;
    }
    location ~* \.(woff2|js|css|svg)$ {
        add_header Cache-Control "public, max-age=604800";
    }
    error_page 404 /404.html;

    gzip on;
    gzip_types text/css application/javascript application/json image/svg+xml;
}
```

deploy with `rsync -a --delete build/docs-site/ server:/srv/ktproto-docs/`.
