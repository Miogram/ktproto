# 0190. invite links, payloads, match codes and slugs hidden

## what

the generated `toString` prints `<hidden>` for more fields, by name in every schema:

- `invite_hash` (`phone.joinGroupCall`), `chat_invite_hash` (`starsSubscription`) and `invite_link`
  (`groupCall`)
- `payload` (invoices, `messageActionPaymentSentMe`), `bot_payload` (`starsTransaction`) and
  `digital_credential_payload` (`auth.firebasePnvIntent`)
- `match_code` (`messages.checkUrlAuthMatchCode`, `messages.acceptUrlAuth`) and `match_codes`
  (`urlAuthResultRequest`)
- `beginning`: the first letters of a word or phrase login code (`auth.sentCodeTypeSmsWord`,
  `auth.sentCodeTypeSmsPhrase`)
- every name ending in `slug`, not only `slug` and `*_slug` (journal 0182); the schemas of today
  have no other, so nothing else changes in the generated code now

and the hand-written `TelegramLink.Invoice` hides its slug, `TelegramLink.Passport` prints the names
of its parameters only (`Passport(parameters={bot_id=<hidden>, nonce=<hidden>, …})`)

## why

with `SessionConfig(logRequestBodies = true)` or an app logging a parsed link, these reached the log:
an invoice slug pays the invoice, a group call invite hash joins as a speaker, a match code confirms a
url login, the beginning of a login word gives part of the code away, and a passport request carries
the bot's nonce and callback url

## based on

- ported from PR #1 by wqzw (`KotlinGenerator.kt` hidden names, `Links.kt` `Invoice` and `Passport`)
- https://core.telegram.org/api/links#invoice-links
- https://core.telegram.org/api/links#telegram-passport-links
- https://core.telegram.org/api/url-authorization
- https://core.telegram.org/api/auth
- `docs/11-18-sec-review.md` L22, L23 (journals 0182, 0183)

## verification

new tests `KotlinGeneratorTest.inviteLinksPayloadsMatchCodesAndEverySlugAreHidden`,
`HiddenFieldsTest.matchCodesLoginWordsCredentialPayloadsAndSlugsAreHidden` (the generated
`CheckUrlAuthMatchCode`, `SentCodeTypeSmsWord`, `FirebasePnvIntent`, `InputInvoiceSlug`), and
`Invoice` and `Passport` in `SecretsInToStringTest.theBearerSecretsOfLinksAreHidden`.

the generator test against the generator before the change (a worktree of the previous commit with
the new test copied in):

```
$ ./gradlew -q -p build-logic test --tests '*KotlinGeneratorTest*'
13 tests completed, 1 failed
BUILD FAILED in 10s
inviteLinksPayloadsMatchCodesAndEverySlugAreHidden(): AssertionFailedError: a group call invite
```

with the change:

```
$ ./gradlew -q -p build-logic test && ./gradlew :ktproto-api:test --tests "*HiddenFieldsTest" :ktproto-client:test --tests "*SecretsInToStringTest" --tests "*LinksTest"
BUILD SUCCESSFUL in 1m 7s
```

test results: `KotlinGeneratorTest` 13, `TlParserTest` 8, `VersionSourceTest` 3, `HiddenFieldsTest`
6, `SecretsInToStringTest` 3, `LinksTest` 4, none skipped or failed

## left

- `TelegramLink.LanguagePack.slug` stays visible: a language pack name is public
