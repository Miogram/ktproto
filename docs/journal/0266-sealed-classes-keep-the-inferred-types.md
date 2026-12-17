# 0266. sealed classes keep the inferred types

## what

- a tl type with several constructors is a `sealed class Type<Name> : TlCombinator()` instead of a `sealed interface`,
  and its constructors (objects, `Undecodable` too) extend it; a method extends `TlMethod<R>` (`ktproto-core`, an
  abstract `TlCombinator` that is a `TlFunction<R>`), generic ones (`InvokeWithLayer<X> : TlMethod<X>`) as well; a lone
  constructor extends `TlCombinator` as in journal 0265. so every class has one superclass, which carries the base
- `Undecodable` gives a field table (its bytes and its unknown constructor) and keeps its own `toString`; its
  equality is the same (the same bytes and unknown constructor), its hash now the shared one

## why

journal 0265 made every class extend `TlCombinator` beside its type's sealed interface or `TlFunction<R>`. a value that
is one of two constructors then had two unrelated common supertypes, and kotlin approximates such a type in a
declaration (a function without a declared return type, the element type of a `map`) to `TlObject`, their own common
supertype. the app's `ArticleInput.kt` stopped compiling:

```
ArticleInput.kt:160:69 Argument type mismatch: actual type is 'List<TlObject>', but 'List<TypePageListOrderedItem>' was expected.
ArticleInput.kt:162:27 Argument type mismatch: actual type is 'List<TlObject>', but 'List<TypePageListItem>' was expected.
```

with the base under the type, the type is again the most specific common supertype, and `TlMethod<R>` does the same for
methods (before 0265 the common supertype of two methods of one result was `TlFunction<R>`; now it is `TlMethod<R>`, a
`TlFunction<R>`). the source of an app stays as it was; code compiled against the interfaces must be compiled again
(an interface became a class)

## based on

- https://kotlinlang.org/spec/type-inference.html (common supertype, approximation of intersection types)
- ADR 0002, ADR 0007 (the stand-in is still nested in its type and only its type's decoder names it)

## verification

failing first: the new `InferredTypesTest` on `f38a4fc` (a detached worktree with only the test added):

```
/tmp/standalone-gradle.sh /tmp/ktpfirst/ktp-first :ktproto-api:compileTestKotlin --continue
e: InferredTypesTest.kt:31:50 Initializer type mismatch: expected 'List<TypePageListOrderedItem>', actual 'List<TlObject>'.
e: InferredTypesTest.kt:32:40 Initializer type mismatch: expected 'List<TypeInputPeer>', actual 'List<TlObject>'.
e: InferredTypesTest.kt:39:51 Initializer type mismatch: expected 'List<TlFunction<ResolvedPeer>>', actual 'List<TlObject>'.
BUILD FAILED in 13s
```

this change, on the build pc:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-slim :build-logic:test :ktproto-core:test :ktproto-core:animalsnifferMain \
  :ktproto-api:test :ktproto-mtproto:test :ktproto-secret:test :ktproto-session:test :ktproto-client:test \
  :ktproto-testing:compileTestKotlin :integration-tests:compileIntegrationTestKotlin :ktproto-android:compileDebugUnitTestKotlin \
  :docs-samples:compileDebugUnitTestKotlin :ktproto-api:jar :ktproto-core:jar \
  :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug --continue
BUILD SUCCESSFUL in 11m 53s
scripts/test-summary.py
build-logic 39 tests 0 failed, ktproto-api 38 0, ktproto-client 361 0, ktproto-core 36 0, ktproto-mtproto 10 0,
ktproto-secret 7 0, ktproto-session 121 0
scripts/tree-shaking-report.py
api classes kept by r8: 148, top-level 82 of 2956; every check ok
```

the app (integrate/041 `0f5b521d3`, a detached worktree, against this checkout):

```
MIOGRAM_PC=1 /tmp/wt-tlcheck-gradle.sh :app:compileProdDebugKotlin :app:compileProdDebugUnitTestKotlin \
  :app:compileProdReleaseKotlin -Ppixels.host -Ppremium.dir= -Pkotlin.daemon.jvmargs=-Xmx5g --continue
on f38a4fc: BUILD FAILED, the two errors above in :data:ktproto (debug and release), nothing after it compiled
on this change: BUILD SUCCESSFUL in 3m 4s, no errors
```

size, dex bytes:

| build | whole api schema through r8 (journal 0265's harness) | r8 probe release |
|---|---|---|
| `61d53cb`, before journal 0265 | 2,600,612 | 438,848 |
| `f38a4fc`, journal 0265 | 2,092,976 | 410,144 |
| this change | 2,069,852 | 412,216 |

the harness needs r8's mapping output (`--pg-map-output`), as journal 0265's runs had it: without it r8 keeps the
classes' line tables as they are, and the same jars came to 2,271,400 bytes

## left

- an app compiled against the interfaces of `61d53cb` or `f38a4fc` must be compiled again; the app builds ktproto from
  source, so it always is
