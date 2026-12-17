# 0267. equal only within one constructor

## what

`TlCombinator.equals` (journal 0265) compares the constructor number before the fields. a value of one constructor is
never equal to a value of another, also when r8 has merged their classes into one

## why

miogram 0.3.8 build 2167 showed "is recording audio" for someone typing. r8's horizontal class merging puts classes of
one shape (the fieldless `object`s, constructors whose fields have the same types) into one class that tells them apart
by a hidden id: in that build `SendMessageTypingAction`, `SendMessageRecordAudioAction`, `SendMessageChooseStickerAction`
and others were one class (`o0g`, a `$r8$classId` byte). the shared `equals` checked `javaClass` and then the fields,
none for an object, so every merged object equalled every other, and the app's `when (action) { SendMessageRecordAudioAction
-> … }` took its first branch for any of them. before journal 0265 each class had its own (data object) `equals`, which r8
merged as dispatch on the id and kept right. `hashCode` already started from the constructor number, `toString` reads
the shape through the dispatched `tlFields`, and `is` checks are safe because r8 does not merge classes a type check
names. so only `equals` was wrong: any comparison of two values of merged constructors, an object or with equal fields

## how it was checked

`TlCombinatorTest` stands in for a merged class (one class whose instances give different constructor numbers): on
`cb2309b` both its tests fail (two fieldless constructors equal; two constructors with the same field equal), with the
fix they pass. the app's next release build is checked with its gate
