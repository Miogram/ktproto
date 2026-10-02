# 0024. commit the tl generator sources

## what

the `build/` rule in `.gitignore` also matched the package directory
`build-logic/src/**/cn/ellerotta/ktproto/build/`, so the tl parser, the code generator, the
gradle task and their tests were never committed. a fresh clone failed in
`:build-logic:compileKotlin` with `Unresolved reference 'cn'`. added `!**/src/**/build/` and
committed the seven files

## why

reported from a clean checkout on another machine; local builds passed because the files
existed on disk

## verification

fresh clone of both repositories into an empty directory, then `./gradlew -p build-logic test`,
`./gradlew build` in `ktproto` and `./gradlew :app:assembleDebug` in `ktproto-poc`

## left

ci on github would have caught this, it has not run remotely yet
