# 0229. prebuilt libraries and a documentation site

## what

- licence: the owner chose the gnu gpl version 3 only (2 december 2026). `LICENSE` holds the text (the same as the
  app's public release), every pom says `GNU General Public License v3.0 only`
  (`https://www.gnu.org/licenses/gpl-3.0.txt`, distribution `repo`); README, AGENTS, NOTES and PLAN no longer call
  the project closed source
- publishing moved to the vanniktech maven-publish plugin (0.37.0) in the convention plugin `ktproto.publishing`:
  - poms from the `POM_*` entries of `gradle.properties` (url, inception year, licence, developer, scm, issue
    tracker) and each module's `description`
  - sources jars without comments: `StripCommentsTask` copies a module's main sources (the generated tl and version
    sources included) and runs `scripts/mirror_tool.py strip` on them; `sourcesJar` and the aar's `sourceReleaseJar`
    take that copy
  - javadoc jars from dokka 2.3.0 (`ktproto.dokka`): module docs in each module's `Module.md`, source links to the
    tag `v<version>`, the guides' colours and font
  - gradle module metadata as before; the android module publishes its release aar
  - signing only when `signingInMemoryKey` (and optionally `signingInMemoryKeyId`, `signingInMemoryKeyPassword`) is
    set, as a gradle property or `ORG_GRADLE_PROJECT_*` variable; local builds stay unsigned
  - repositories: maven local, `staging` (`build/maven-repo`, for projects that ship prebuilt artifacts),
    `forgejo` (`https://git.miogr.am/api/packages/Miogram/maven`, `-Pktproto.forgejo.url` for the lan address),
    `githubPackages` (`https://maven.pkg.github.com/Miogram/ktproto`); credentials `<name>Username` and
    `<name>Password` from properties or the environment, never in the repository. maven central (`publishToMavenCentral`)
    exists only with `ktproto.public=true`
- `ktproto-bom`: a java platform with every published module
- `ktproto-testing` is published and documented for apps' tests
- api and implementation dependencies checked: a module exposes another with `api` only where its public types
  appear (client: session, api, secret, coroutines); the transport keeps crypto as `implementation` (runtime scope
  in its pom)
- the generator marks the boilerplate members of generated classes (`serializeBare`, `decode`, `decodeBare`,
  `decodeResult`, `methodName`, `constructorId`, `CONSTRUCTOR_ID`, `equals`, `hashCode`, `toString` and the decoder
  companions) `@suppress`, so the api reference shows the constructors and their fields: 12 092 pages for
  `ktproto-api` instead of 34 974, the api javadoc jar 34 mb
- `.github/workflows/publish.yml` for tags `v*`, plain shell steps only (the organisation allows no third-party
  actions): tag and version check, `scripts/check-all.sh --no-integration`, github packages, maven central when
  `ktproto.public=true` and its secrets exist, a github release with the changelog section
- the documentation site, `./gradlew docs` into `build/docs-site`: vitepress 1.6.4 for the guides in `docs-site/`
  (pinned with hashes in `package-lock.json`, `npm ci --prefer-offline`), dokka's multi-module html under `/api/`.
  guides: getting started, installation, architecture, sessions and dcs, files, secret chats, android, testing, r8,
  layer upgrades, publishing, faq; written for the public (nothing from `docs/` is copied or cited). miogram's m3
  colour roles from the website's tokens, google sans flex (ofl, licence next to the font), light and dark, in both
  the guides and the api reference; no logo
- `docs-samples`: an android library, not published, with the guides' code as `// #region` snippets; its tests run
  the samples against `FakeCluster`
- `scripts/publish-mirror.sh`: the public copy of the repository (`scripts/README-mirror.md`)
- `samples/maven-consumer` resolves the modules through the bom

## why

the owner: "can we prepare ktproto to be pushed as prebuilt libs? with really cool docs". apps should take ktproto
as artifacts with one version instead of an included build, and its users need guides and an api reference

## based on

- https://central.sonatype.org/publish/requirements/ (pom, sources, javadoc, signatures)
- https://central.sonatype.org/register/namespace/ (namespace verification)
- https://vanniktech.github.io/gradle-maven-publish-plugin/
- https://kotlinlang.org/docs/dokka-module-and-package-docs.html
- https://forgejo.org/docs/latest/user/packages/maven/
- https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry
- https://jitpack.io/docs/BUILDING/
- https://vitepress.dev/guide/markdown#import-code-snippets

## verification

```
./gradlew -p build-logic test
BUILD SUCCESSFUL

./gradlew publishToMavenLocal -Pversion=0.4.7-publishtest --max-workers=2
BUILD SUCCESSFUL in 6m 21s
~/.m2/repository/cn/ellerotta/ktproto/: ktproto-android (aar), -api, -bom (pom, module), -client, -core, -crypto,
-mtproto, -secret, -session, -testing, -transport; each jar or aar with -sources.jar, -javadoc.jar, .pom, .module
every pom: name, description, url, licence name and url, developer, scm url, connection and developer connection,
issue url present; dependencies compile scope, ktproto-crypto runtime in ktproto-transport; the bom manages all
ten modules. the sources jars hold no comment lines

/tmp/ktproto-consumer (version catalog, platform(ktproto-bom), mavenLocal limited to the group):
./gradlew run printClasspath
annotations-23.0.0.jar kotlin-stdlib-2.4.21.jar kotlinx-coroutines-core-jvm-1.11.0.jar ktproto-api … ktproto-transport
consumer ok: ktproto 0.4.7-publishtest-a2bbac6-dirty, layer 229, dc 2, user 2234

./gradlew :docs-samples:compileDebugKotlin :docs-samples:testDebugUnitTest
BUILD SUCCESSFUL in 6m 10s, 17 tests, 0 failed

./gradlew docs --max-workers=2
BUILD SUCCESSFUL in 8m 24s, build/docs-site 189 mb

python3 scripts/mirror_tool.py selftest
24 cases pass
```

## left

- the repository is private: maven central and jitpack wait until the owner makes it public (namespace
  `cn.ellerotta`, `am.miogr` or `io.github.miogram`, a portal token, a signing key, the secrets, then
  `ktproto.public=true`; `docs-site/guide/publishing.md`)
- the forgejo maven registry and the docs host `ktproto.miogr.am` (dns, nginx) are not set up; nothing was published
  or deployed
- dokka warns about three unresolved kdoc links that were there before (`Primitives.kt` `[value]`,
  `FakeSecretChats.kt` `[chat]`, `FakeSecretPeer.kt` `[message]`)
