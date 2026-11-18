# 0182. more fields hidden in generated tostring

## what

the generated `toString` prints `<hidden>` for more fields, by name in every schema:

- `encryption_key`, `encryption_iv`: the aes key and iv of a cdn file (`upload.fileCdnRedirect`)
- `codes`: login codes (`account.invalidateSignInCodes`)
- `hash` when it is a `string`: invite and confirmation hashes (`messages.checkChatInvite`,
  `messages.importChatInvite`, `account.sendConfirmPhoneCode`, `inputInvoiceChatInviteSubscription`);
  the `hash:long` of cached lists stays visible
- `slug` and every `*_slug`: gift codes, invoices, chat lists, business links, collectible gifts
- `start_param`: bot start parameters (`messages.startBot`, web views)
- `receipt`: store receipts (`payments.assignAppStoreTransaction`) and firebase receipts

review L22 ticked

## why

review L22 of 18 november 2026: with `SessionConfig(logRequestBodies = true)` the generated
`toString` still wrote the cdn file key, login codes, invite hashes and gift slugs into the log

## based on

- https://core.telegram.org/cdn
- https://core.telegram.org/api/links
- `docs/11-18-sec-review.md` L22

## verification

new test `KotlinGeneratorTest.cdnKeysInviteHashesSlugsAndStartParametersAreHidden`, first against the
generator before the change (the old `KotlinGenerator.kt` put back for the run):

```
$ ./gradlew -q -p build-logic test --tests '*KotlinGeneratorTest*'
12 tests completed, 1 failed
BUILD FAILED in 3s
```

with the change:

```
$ ./gradlew -p build-logic test
BUILD SUCCESSFUL in 2s
```

`build-logic/build/test-results/test`: `KotlinGeneratorTest` 12, `TlParserTest` 8,
`VersionSourceTest` 3, none skipped or failed

## left

- `key:string` stays visible (lang pack keys, json keys), so the stream key of
  `phone.groupCallStreamRtmpUrl` is still printed next to its hidden url
