# 0177. secret chat crypto: the key copy of each message is zeroed

## what

- `SecretChatCrypto.encrypt` and `decrypt` build an `AuthKey` from the chat key for the key
  derivation, and `AuthKey` copies the bytes it is given. both now zero that copy in a `finally`
  once the message is done (`wipe`), and `encrypt` zeroes its plaintext buffer on every path; the
  caller's key is never touched
- tests: `SecretChatCryptoTest.wipingTheKeyCopyLeavesTheCallersKey` (the caller's key is the same
  after an encryption and two decryptions, and still decrypts). the copy itself is local to the
  call, so no test can look at it before or after

## why

review of 18 november 2026, L8: each encrypted or decrypted message left an un-zeroed copy of the
chat key on the heap, readable by someone who can read the process's memory until the garbage
collector reused it

## based on

- `docs/11-18-sec-review.md` L8
- journal 0129 (byte array secrets are zeroed after use)

## verification

```
~/.miogram-bridge/with-gradle-lock.sh ./gradlew :ktproto-crypto:test --continue
BUILD SUCCESSFUL in 7s
testsuite name="cn.ellerotta.ktproto.crypto.AuthKeySampleCryptoTest" tests="6" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.PasswordSrpTest" tests="4" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.PrimalityTest" tests="5" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.PrimitivesTest" tests="14" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.RecentPrimesTest" tests="1" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.RsaPemTest" tests="2" skipped="0" failures="0" errors="0"
testsuite name="cn.ellerotta.ktproto.crypto.SecretChatCryptoTest" tests="13" skipped="0" failures="0" errors="0"
```

## left

- the aes key schedule inside `Cipher` and `BigInteger` values cannot be zeroed (NOTES, security
  review)
