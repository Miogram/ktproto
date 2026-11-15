# 0159 - a strongbox that refuses

## what

- `androidKeystoreKey`: when making the key in strongbox throws any `ProviderException` (not only its subclass
  `StrongBoxUnavailableException`), the entry is deleted in case half of it was made, and the key is made in the tee

## why

a miogram tester could not log in (a Xiaomi 2412DPC0AG, MediaTek MT6899, android 16): the first step stopped with
"Keystore key generation failed", and the app crashed once where the session's key is made lazily on a worker. the
tester's log has the cause: `KeyStoreException: Not implemented (internal Keystore code: -100)`, `Error::Km(UNIMPLEMENTED)`,
for the strongbox key (aes, 256 bit, gcm, no padding, no auth). the phone reports a strongbox that cannot make that key,
and android throws a bare `ProviderException` for it, not `StrongBoxUnavailableException`, which was the only one caught

## verification

`:ktproto-android:compileReleaseKotlin`; the keystore is not in robolectric, so the fallback itself runs only on a phone.
not yet confirmed by the tester
