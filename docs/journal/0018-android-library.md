# 0018. add the android library module

## what

- `ktproto-android`: `com.android.library` with agp's built-in kotlin, explicit api mode,
  minSdk 31, compileSdk 37; re-exports `ktproto-client`; adds `androidClientConfig`,
  `androidSessionStorage` and `sessionFile`
- convention plugins `ktproto.android-library` and `ktproto.android-application`, because agp
  lives on the build-logic classpath and can only be applied by id from there
- no consumer proguard rules (no reflection anywhere)

## why

the library is meant for android apps; session files go to `noBackupFilesDir` so auth keys are
not copied into cloud backups

## based on

- https://developer.android.com/build/releases/gradle-plugin (agp 9.4, built-in kotlin)

## verification

```
./gradlew :ktproto-android:testDebugUnitTest :ktproto-android:assembleRelease
BUILD SUCCESSFUL in 37s
ktproto-android (testDebugUnitTest)   tests 2  skipped 0  failed 0
ktproto-android-release.aar
```

first attempts failed because the agp plugin id could not be resolved outside build-logic and
because `kotlin("test")` does not pick the junit 5 variant in android unit tests; fixed with the
convention plugins and `kotlin-test-junit5`

## left

nothing
