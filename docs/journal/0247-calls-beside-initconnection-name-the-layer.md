# 0247. calls beside initconnection name the layer

## what

a layer 236 build of the app (0.3.0) failed on its chats screen with
`MtProtoException: cannot decode result: unexpected constructor 0xd49f34c6 for Chat`, in `stories.getAllStories`
(retraced: `TypeChat.decode` < `TypeAllStories.decode` < `GetAllStories.decodeResult` < `TlReader.readRecovering`
< `MtProtoSession.onRpcResult`)

`0xd49f34c6` is no misread: it is `channel` as layers 229 to 235 have it. layer 236 gave `channel` the flags
`in_news` and `forum_sidebar` (two `true` flags, no bytes) and the number `0x7ad15240`. `stories.allStories`,
`peerStories`, `storyItem` and everything inside them kept their numbers and layout from 229 to 236, so an answer in
layer 229 decodes up to its first channel and fails there, with this message. telegram answered that call in layer 229

the session sent `invokeWithLayer(236, initConnection(...))` around the first api call of a session or key only and
every other call bare. telegram saves the layer with the key when it runs `initConnection` (/api/invoking, "saving
client info") and runs parallel calls in any order (/api/invoking, "sequential requests"). a key kept from the 0.2.9
build (layer 229, the stored temporary key and config, journal 0153) starts the session with no round trip of its own:
the chats screen sends its calls together, and a call telegram ran before the one carrying `initConnection` got the
saved layer 229. a new key gets `CONNECTION_NOT_INITED` for such a call instead, which the session already sends again

- `MtProtoSession.prepare`: until the call carrying `initConnection` is answered, every other api call goes in
  `invokeWithLayer(LAYER, query)` (`ConnectionInit.withLayer`, new); after the answer calls go bare as before. a call's
  wrapper (none, layer, init) is decided again whenever it gets a new msg_id
- `TelegramClient` and the cdn sessions implement `withLayer`; the protocol log names the wrapper a call went in
- the decoding was checked first, since the report read like a misaligned reader:
  - `StoriesDecodeTest`: `stories.allStories` with every layer 236 field, by hand from the schema lines and by the
    encoder, compared byte by byte and decoded; with layer 229's channel number it fails with the phone's message
  - `SchemaWireFormatTest`: every api constructor and non-generic method, written from its schema line by the
    test's own reader with no optional field, each flag bit alone and every optional field, decodes with the
    generated decoder and encodes back to the same bytes (8234 layouts). nothing differs; the codegen change of
    journal 0238 (c525291) moved only packages
  - the generated decode of every type reachable from `stories.allStories` (story items, forward header, media and
    media areas, coordinates, geo points and addresses, privacy rules, views, reaction counts, reactions, documents,
    peers, chats, users, the stealth mode) is among those layouts

## why

a phone updated from a layer 229 build failed to show its stories, and any call of the first moments after an update
could get an answer of the old layer

## based on

- https://core.telegram.org/api/invoking#saving-client-info: the layer `initConnection` was wrapped in is saved, after
  a successful `initConnection` calls need no `invokeWithLayer`
- https://core.telegram.org/api/invoking#sequential-requests: "the server processes parallel requests in arbitrary order"
- `git show 24a8581^:schema/api.tl`: `channel#d49f34c6` with the fields of `channel#7ad15240` but `in_news` and
  `forum_sidebar`

## verification

```
retrace of the phone's trace with ~/miogram-mappings/miogram-0.3.0-6ec68fa.txt.gz:
Caused by: cn.ellerotta.ktproto.tl.TlDecodeException: unexpected constructor 0xd49f34c6 for Chat
	at cn.ellerotta.ktproto.api.types.TypeChat$Companion.decode(TypeChat.java:23)
	at cn.ellerotta.ktproto.api.types.stories.TypeAllStories$Companion.decode(TypeAllStories.java:17)
	at cn.ellerotta.ktproto.api.functions.stories.GetAllStories.decodeResult(FunctionsStories.kt:544)
	at cn.ellerotta.ktproto.tl.TlReader.readRecovering(TlReader.kt:227)
	at cn.ellerotta.ktproto.session.MtProtoSession.onRpcResult(MtProtoSession.kt:2325)

git show 24a8581^:schema/api.tl | grep -c '^channel#d49f34c6'
1

before the fix:
./gradlew :ktproto-session:test --tests '*TemporaryKeysTest.callsSentBeforeInitConnectionIsAnsweredCarryTheLayer'
TemporaryKeysTest > callsSentBeforeInitConnectionIsAnsweredCarryTheLayer() FAILED
    org.opentest4j.AssertionFailedError: every call out before initConnection was answered names the layer ==> expected: <4> but was: <1>

./gradlew :ktproto-api:test --tests '*StoriesDecodeTest*' --tests '*SchemaWireFormatTest*'
BUILD SUCCESSFUL (3 tests; 8234 layouts, the count a println gave in the run below)

the schema check catches a misplaced flag: with storyItem's fwd_from read under flags.18 in the test's schema
    org.opentest4j.AssertionFailedError: 2 layouts differ from the schema:
    storyItem (flags.18 alone): TlDecodeException: unexpected constructor 0x0 for MessageMedia
    storyItem (every optional field): TlDecodeException: unexpected constructor 0xf for Vector

after the fix:
./gradlew :ktproto-session:test :ktproto-api:test
BUILD SUCCESSFUL in 2m 13s
ktproto-api (test)                            tests    27  skipped   0  failed   0
ktproto-session (test)                        tests   114  skipped   0  failed   0

./gradlew :ktproto-client:test
ktproto-client (test)                         tests   331  skipped   0  failed   2
UploadPaceTest > anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink() FAILED (Timed out waiting for 90000 ms)
SecretChatsTest > messagesGoBothWaysInOrderAndAreAcknowledged() FAILED
again, the two classes alone: SecretChatsTest passes, UploadPaceTest fails the same way
on 24a8581 without this change (a worktree of origin/main, same machine):
UploadPaceTest > anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink() FAILED (Timed out waiting for 90000 ms)
```

## left

- telegram's answer was not seen on the wire: the layer 229 channel in a layer 236 build's answer, the unchanged
  stories layout and the documented order of parallel calls point to this race and to nothing else found
- /api/invoking also says telegram may send constructors of an older layer in some cases (updates from big channels)
  and asks to treat that as a 500 error: reconnect, `initConnection` again, `updates.getDifference`. the session does
  not do that; such an answer still fails to decode
- `UploadPaceTest.anUploadInLargePartsStartsOverInSmallOnesOnASlowUplink` times out on the mac with and without this
  change; not looked into here
