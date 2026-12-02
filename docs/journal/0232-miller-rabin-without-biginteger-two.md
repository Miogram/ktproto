# 0232. miller-rabin without BigInteger.TWO

## what

- `millerRabin` (ktproto-crypto, `Primality.kt`) moved its base into `2..n-2` with `BigInteger.TWO`, a field android
  has only from api 33. on android 12 and 12l (api 31 and 32, the library's minSdk is 31) the first round would throw
  `NoSuchFieldError` instead of testing the prime. it adds a file-level `BigInteger.valueOf(2)` now, as
  `DiffieHellman.kt` and `PasswordSrp.kt` (whose comment already said why) do
- `BigInteger.TWO` is in miogram 0.2.8's release dex (`dexdump` of `miogram-0.2.8-local.apk`:
  `Ljava/math/BigInteger;.TWO:Ljava/math/BigInteger;`, once), so the field went out in a release

## when it runs

`DhChecks.checkDhParams` calls `millerRabin` on `dh_prime` and `(dh_prime-1)/2` only when the prime is neither telegram's
known 2048-bit prime (`KNOWN_SAFE_PRIME`) nor one of the 8 primes already verified this run. every `checkDhParams`
call is affected:

- the auth key exchange (`AuthKeyExchange`, `server_DH_inner_data`): every new permanent or temporary (pfs) key
- two-step verification (`PasswordSrp.answer` and `newPassword`): logging in with a cloud password, setting or changing it
- secret chats (`SecretChatDh.checkParams`, the `p` and `g` of `messages.getDhConfig`)

telegram's servers send the known prime today, so it did not crash anyone yet; a server sending another prime (a
rotated one, a test setup, a proxy in the middle) would have crashed android 12 and 12l on login, on the 2fa password
or on starting a secret chat instead of checking it

## why

the app's lint (`NewApi` with `checkDependencies`) never checks kotlin jvm modules: agp lints in partial analysis and
lint's api detector skips a module that is not android, even with `com.android.lint` applied (miogram journal 1276).
a class file scan of the jvm modules against `platforms/android-37.0/data/api-versions.xml` found this field; journal
0233 adds the permanent check

## based on

- https://core.telegram.org/mtproto/security_guidelines#diffie-hellman-key-exchange
- `api-versions.xml`: `<field name="TWO" since="33"/>` on `java/math/BigInteger`

## verification

on the build pc (`~/macrun/wt-ktproto-lintjvm`, this branch on c8086cd):

- before the fix, with journal 0233's check: `./gradlew animalsnifferMain --continue`: `BUILD FAILED`,
  `[Undefined reference] cn.ellerotta.ktproto.crypto.(Primality.kt:40) >> java.math.BigInteger java.math.BigInteger.TWO`,
  "1 AnimalSniffer violations were found in 1 files", every other module clean
- after it: `./gradlew animalsnifferMain :ktproto-crypto:test`: `BUILD SUCCESSFUL`, crypto 45 tests, 0 failures
- the class file scan of core, crypto, transport, mtproto, api, secret, session and client against
  `android-37.0/data/api-versions.xml` with minSdk 31: "6305 classes, 38797 distinct references, 0 findings"
  (before the fix it listed `api 33.0 field java/math/BigInteger.TWO ktproto-crypto`)

## left

nothing
