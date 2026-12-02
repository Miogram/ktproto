# 0233. animal sniffer against android api 31

## what

- `ktproto.kotlin-library` applies `ru.vyarus.animalsniffer` 2.0.1 to every published jvm module (`ktproto-*`: core,
  crypto, transport, mtproto, api, secret, session, client, testing) with gummy bears' android api 31 signature
  (`com.toasttab.android:gummy-bears-api-31:0.16.0@signature`). `animalsnifferMain` checks the main classes, is part
  of `check`, so `./gradlew build`, `scripts/check-all.sh` and ci run it, and fails on any java api the module calls
  that android 12 does not have. test sources are not checked
- versions pinned in `gradle/libs.versions.toml` (`animalsniffer`, `gummyBears`); `gradle/verification-metadata.xml`
  has the plugin, `animal-sniffer` 1.24 with its asm 9.7 and commons-io, and the signature
  (`./gradlew --write-verification-metadata sha256 help`, only additions)
- the app runs the same tasks of the modules it ships in its release ci (miogram journal 1276)
- `AGENTS.md` known traps and `docs/TESTING.md` say so

## why

the minSdk is 31, and the jvm modules compile against jdk 17: a java api added to android later compiles and throws
`NoSuchMethodError` or `NoSuchFieldError` on android 12. the app's lint does not catch it: agp lints in partial
analysis and lint's `NewApi` skips a module that is not android, even with `com.android.lint` applied (miogram
journal 1276). journal 0232's `BigInteger.TWO` got into a release that way

the app has no core library desugaring, so it is the plain signature, not one with the desugared library's apis.
the signature is stricter than art in one known place: the jdk 9 `ByteBuffer.position(int)` returning `ByteBuffer`
(art has it from api 29, not as public api), which no ktproto module calls; call it through `Buffer`

## based on

- https://github.com/open-toast/gummy-bears
- https://xvik.github.io/gradle-animalsniffer-plugin

## verification

on the build pc (`~/macrun/wt-ktproto-lintjvm`, on c8086cd):

- before journal 0232's fix: `./gradlew animalsnifferMain --continue`: `BUILD FAILED`, only
  `:ktproto-crypto:animalsnifferMain`: `[Undefined reference] cn.ellerotta.ktproto.crypto.(Primality.kt:40)
  >> java.math.BigInteger java.math.BigInteger.TWO`; api, client, core, mtproto, secret, session, testing and transport
  passed. `./gradlew :ktproto-crypto:check --dry-run` lists `:ktproto-crypto:animalsnifferMain`
- after it: `./gradlew animalsnifferMain :ktproto-crypto:test` and the poms and module metadata of every published
  module: `BUILD SUCCESSFUL`
- publishing: `generatePomFileForMavenPublication` and `generateMetadataFileForMavenPublication` of all eleven
  published modules (bom and android included) before the change (on f573ab0) and after: the poms are identical, the
  `.module` files differ only in the size and hashes of the crypto and session jars, whose code changed (0232, 0231),
  no variant, attribute or dependency changed
- from the app (`:ktproto:ktproto-<module>:animalsnifferMain` of the eight shipped modules): `BUILD SUCCESSFUL`

## left

nothing
