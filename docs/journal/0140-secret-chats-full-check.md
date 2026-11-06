# 0140. secret chats: edge cases and the full check

## what

- `SecretChatsEdgeTest`: older message constructors (`decryptedMessage45`, `17`, `8`, the layer 8
  service) turned into `decryptedMessage`; documents sent as `decryptedMessageMediaDocument45` to
  a peer below layer 143 (one over 2 gb refused), spoiler and custom emoji entities dropped below
  144, strike below 101; a `messages.getDhConfig` prime that is not prime stops `request` with
  `SecurityCheckException`; an unreadable stored chat is skipped and a second `start` refused; a
  `decryptedMessageActionTyping` of the peer reaches the app with its action; a message relayed
  again after the chat ended is dropped and the chat stays discarded
- `SecretChats`' layer helpers (`normalized`, `forLayer`, `supported`, `randomIdOf`) are internal
  instead of private, for those tests
- kover leaves out the generated end-to-end schema (`cn.ellerotta.ktproto.secret`) as it leaves
  out the generated api and mtproto schemas: generated equality and flag branches would otherwise
  count against the hand written code (the round trip test still runs every constructor)

## why

the full check of the secret chat work failed `koverVerify` (branches 70.1 % against 72 %): 916
generated branches of the secret schema at 59.9 % had entered the total; the client's secret chat
package had 62.2 % of its branches covered

## based on

- AGENTS.md, definition of done
- journals 0134 to 0139

## verification

```
./gradlew -p build-logic test
BUILD SUCCESSFUL in 7s

./gradlew build :koverXmlReport :koverHtmlReport :koverVerify :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
BUILD SUCCESSFUL in 4m 20s
scripts/tree-shaking-report.py: exit 0, secret chat schema classes kept by r8: 0,
  top-level api classes 2731 generated, 80 kept, release dex 343,524 bytes
scripts/coverage-summary.py: TOTAL lines 93.5% (4906/5248) branches 72.8% (3288/4517),
  cn.ellerotta.ktproto.client.secret lines 90.4% branches 67.3%
scripts/test-summary.py: TOTAL tests 408 skipped 0 failed 0
  (ktproto-client 180, ktproto-crypto 39, ktproto-secret 6, ktproto-testing 12, build-logic 21)
```

## left

- the app part (repository, database, ui) of Miogram builds on the public api
- mtproto 1.0 end-to-end encryption of clients older than layer 73 is not supported (NOTES)
