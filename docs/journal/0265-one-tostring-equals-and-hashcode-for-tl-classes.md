# 0265. one toString, equals and hashCode for the tl classes

## what

- `TlCombinator` (`ktproto-core`): the base class of every generated constructor and method. its `toString`, `equals`
  and `hashCode` work for all of them over a field table each class gives, `tlFields()`: the class's shape (the class
  name, `(`, the fields' names separated by `,`, a name marked `#` printed through `tlHidden` or `+` through
  `tlMaskPhone`; a fieldless object's shape is its name), then the values in schema order. the generator emits that
  one method per class instead of a `toString`, an `equals` and a `hashCode`
- what the three methods do is the same as before, field by field: byte arrays and `Vector<bytes>` (told at run time by
  a byte array in the list, no other vector holds one) print as previews, compare and hash by content; doubles compare
  as numbers (`0.0 == -0.0`, `NaN` equal to nothing but the same object); a field to hide prints `<hidden>` or `null`
  whatever its type; any other field by its own `toString`, `equals` and `hashCode`; two values are equal only if they
  are of the same class; the hash starts from the constructor number and takes `31 * h +` each field's hash, `0` for
  null, as the generated methods did
- fieldless constructors and methods are `object`s instead of `data object`s: the same text (their name), equal only
  to themselves as before, hashing as their constructor number instead of the compiler's constant
- `constructorId` stays a getter in each class. a stored field in the base would save another 84 kb of dex but makes
  every tl object 4 to 8 bytes bigger and decoding about 9 % slower (below), so the base holds no state
- `tlBytesListEquals`, `tlBytesListHashCode` and `tlBytesListToString` are internal; only generated code called them
- `scripts/tree-shaking-report.py` counts a class as kept when r8 merged it into another or inlined it too (the mapping
  names its members with it): r8 now merges the probe's `GetNearestDc` object into another fieldless object of the same
  base, and the report took that for a removed class

## why

the app's release dex (journal 1744 of the app) carries 2019 tl classes, 1.71 mb, and in them each class's generated
`equals` (218 kb), `toString` (207 kb), `hashCode` (181 kb) and `constructorId` getter (77 kb). one implementation over a
per-class table removes most of it with the same text and the same equality

## based on

- https://core.telegram.org/mtproto/TL (constructors, fields, flags)
- https://core.telegram.org/mtproto/serialize (`bytes`, `Vector`, `double`)
- ADR 0002 (no registry, no reflection: the table is a method of each class, no map of classes)

## verification

failing and guard tests first, on the tree of `61d53cb` (a detached worktree with the new `GeneratedMembersTest`): the
golden `toString` texts were captured from it, the equality tests passed on it:

```
/tmp/standalone-gradle.sh /tmp/ktpbase/ktp-base :ktproto-api:test --tests '*GeneratedMembersTest' ... --continue
GeneratedMembersTest > toStringPrintsTheFieldsInSchemaOrder() FAILED   (the expected list still empty)
7 tests completed, 1 failed
```

every generated sample's `toString`, `hashCode`, equality with its decoded copy and constructor number, written by a
throwaway test before and after (not committed), compared with `diff`:

| module | samples | `toString`, equality, constructor number changed | hash changed |
|---|---|---|---|
| `ktproto-api` | 4952 | 0 | 1766 |
| `ktproto-mtproto` | 78 | 0 | 6 |
| `ktproto-secret` | 144 | 0 | 26 |

every changed hash is a value holding a fieldless object (a `data object` hashed as a compiler constant, an `object` as
its constructor number); 34 of the api ones hold it behind a hidden field (`caption`, `password`, `data`)

this change, on the build pc:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-slim :build-logic:test :ktproto-core:test :ktproto-core:animalsnifferMain \
  :ktproto-api:test :ktproto-mtproto:test :ktproto-secret:test :ktproto-client:test --tests '*SecretsInToStringTest' \
  :ktproto-session:compileTestKotlin :ktproto-client:compileTestKotlin :ktproto-testing:compileTestKotlin \
  :integration-tests:compileIntegrationTestKotlin :ktproto-android:compileDebugUnitTestKotlin \
  :docs-samples:compileDebugUnitTestKotlin :ktproto-api:jar :ktproto-core:jar \
  :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug --continue
BUILD SUCCESSFUL in 2m 11s
scripts/test-summary.py
build-logic 39 tests 0 failed, ktproto-api 38 0, ktproto-client 3 0, ktproto-core 36 0, ktproto-mtproto 11 0,
ktproto-secret 8 0   (the api, mtproto and secret counts include the throwaway dump tests, 4 in all)
scripts/tree-shaking-report.py
api classes kept by r8: 148, top-level 82 of 2956, the same 82 as before; every check ok
```

size. the r8 probe (release dex, `tree-shaking-report.py`): 438,848 bytes before, 410,144 after (debug, no r8:
14,165,600 and 13,047,036). the probe keeps 82 classes, so the whole schema was measured too: r8 9.5.33 over the
`ktproto-core` and `ktproto-api` jars and the kotlin stdlib, `--release --min-api 31`, every api class kept as an app
that reached it would (rules below), output dex bytes:

```
-keep,allowobfuscation,allowoptimization class cn.ellerotta.ktproto.api.** { public <init>(...); public *** decode(cn.ellerotta.ktproto.tl.TlReader); public *** decodeResult(cn.ellerotta.ktproto.tl.TlReader); public static *** INSTANCE; public static *** Companion; }
-keep,allowobfuscation interface cn.ellerotta.ktproto.tl.TlObject { *** serialize(...); }
```

| build | dex bytes |
|---|---|
| before (`61d53cb`) | 2,600,612 |
| this change | 2,092,976 (-507,636) |
| with `constructorId` stored in the base instead of the getters | 2,009,128 (-591,484) |
| with each class's own `equals` and `hashCode` kept, only `toString` shared | 2,501,816 (-98,796) |

the table costs about as much as the `toString` it replaces; the saving is in `equals` and `hashCode`, which read the
same table

speed, a plain jdk 21 on the build pc (no coverage agent), each operation in its own jvm, best of 7 rounds of 2 million
(`toString` 500 000), on the values of `GeneratedMembersTest` (a `user` of 55 fields, a `message` with a geo point and
two entities), two runs each:

| ns per operation | before | after |
|---|---|---|
| `user.equals` | 37.3, 37.3 | 453.5, 448.3 |
| `message.equals` | 42.6, 42.7 | 265.7, 311.7 |
| `user.hashCode` | 45.3, 45.2 | 247.4, 237.9 |
| `message.hashCode` | 23.2, 23.2 | 236.5, 242.8 |
| `user.toString` | 1747.9, 1743.8 | 2358.0, 2357.9 |

encoding and decoding, before and after in turns, 4 rounds (`message` decode and serialize):

```
before decode 135.9 serialize 140.1 | after decode 136.8 serialize 133.9
before decode 133.5 serialize 136.4 | after decode 123.5 serialize 138.8
before decode 129.9 serialize 135.6 | after decode 131.8 serialize 135.8
before decode 129.0 serialize 138.4 | after decode 131.1 serialize 138.6
```

with `constructorId` stored in the base, decoding took 138.8 to 153.6 ns against 128.9 to 139.7 before in the same
turns, and with the getters 132.3 to 136.4: the stored field makes every object bigger, and decoding allocates

`equals` and `hashCode` box the fields and allocate the table twice and once, so a large object compares and hashes
several times slower. nothing on the message path calls them: the session keys its requests by msg_id, the client its
peers by id; the protocol log prints names, not bodies

## left

- an app that keeps tl objects as map keys or compares many of them often pays the slower `equals` and `hashCode`;
  the app's own models are separate classes, its use was not measured on a phone
- the app's release dex with this ktproto: not built here (ktproto only); expected to shrink by about the whole-schema
  figure times the share of the schema the app keeps (1522 of 1792 constructors, 497 of 908 methods)
