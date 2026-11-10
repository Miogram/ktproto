# 0151. no plaintext sessions, the home dc after an answer, owner-only files, hidden secrets, pinned builds

## what

findings L1, L7, L14 (parts 1 and 2), L15 and L16 of the security review of 10 november 2026
(`docs/10-11-sec-audit.md`)

### L1: the encrypted session storage took a plaintext file

- wrong: `EncryptedSessionStorage.load` decoded a file without the `KTPE` magic as a plaintext
  `StoredSession` (the migration from `FileSessionStorage`, journal 0027) and sealed it under the
  keystore key
- attack: whoever can write one file into the app's directory (a path traversal elsewhere in the
  app, a restored data directory, another app with a bug that writes there) plants auth keys, a
  user id and dc addresses of their own. the app then runs inside the attacker's account, and
  without pfs against the attacker's server
- fix: `EncryptedSessionStorage(file, migratePlaintext = false, key)`. off by default, such a file
  loads as no session (the user logs in, the next save replaces it). `androidSessionStorage` has
  the same parameter, off. Miogram calls `androidSessionStorage(context, name)`: its files are
  encrypted since journal 0027 of the library, so it needs no migration and its call site stays
- why: a migration path is only needed by an app that stored plaintext sessions before, and
  only until its users moved; nothing can tell a planted plaintext file from an old honest one.
  rejected: a marker file that ends the migration (whoever writes the session file can delete the
  marker), keeping the migration on (the finding)
- test: `EncryptedSessionStorageTest.aPlantedPlaintextSessionLoadsAsNoSession` (a plaintext
  session of user 666 loads as null, the file stays unsealed, a save replaces it),
  `plaintextSessionIsMigratedOnlyWhenAsked`. on 0.2.1 the first would fail: the planted session loads

### L7: the home dc was stored before it was checked

- wrong: `invokeOn` called `setHomeDc(e.dcId)` for a `PHONE_`, `NETWORK_` or `USER_MIGRATE_X`
  before the call went there, and `qrLogin` did the same for `auth.loginTokenMigrateTo`;
  `setHomeDc` persists. only the dial after it found that the dc has no address
- attack: a server answering `NETWORK_MIGRATE_999` (or a qr token "migrated" to dc 9) left a
  session that failed every call with "no address known for dc 999", also after a restart, until
  the storage was cleared
- fix: the migrated call goes to the new dc as before, but the dc becomes the home dc only after
  it answered: with a result, or with an rpc error of its own (`SESSION_PASSWORD_NEEDED` after
  `USER_MIGRATE` or a qr token must leave `checkPassword` on that dc). a dial or transport failure
  leaves the old home dc, in memory and in the storage. while the call waits for the answer, the
  new dc is treated like the home dc (no `auth.importAuthorization` there, as before).
  `setHomeDc` does nothing when the dc does not change, so one `HomeDcChanged` per move. the main
  session of the new dc is opened before it becomes home now, so the switch (`setHomeDc`, and
  `authorized` when a login moves the home dc) makes it the followed home session (`followHome`:
  its pushes go to `rawUpdates`, its state to `state`); `watch` used to decide that once, when a
  session opened, which the old order hid. Miogram's `:data:ktproto` tests found it (stories and
  secret chat updates after a `PHONE_MIGRATE` login never arrived)
- why: a migration error is a hint until the named dc proves to exist; switching after any
  answer of the dc keeps the login flows (sendCode on dc 1, then signIn there) and the password
  check working. rejected: switching only after a result (a `SESSION_PASSWORD_NEEDED` after a
  migration would leave the password check on the old dc), validating the dc id against the
  config (a migration may name a dc the cached config does not list yet; the dial already says it)
- test: `TelegramClientTest.aMigrationToADcThatCannotBeReachedLeavesTheHomeDc` (dc 2 answers
  `NETWORK_MIGRATE_999`: the call fails, dc 2 stays home in the client and the storage, no
  `HomeDcChanged`, the next call works), `aMigrationMovesTheHomeDcOnceTheNewDcAnswered`,
  `QrLoginTest.aTokenMovedToADcThatCannotBeReachedLeavesTheHomeDc`; the phone migration and qr
  tests (home dc moves, a cloud password checked after the scan on the new dc) still pass. on 0.2.1
  the first and the qr test would fail: the home dc is 999 or 9

### L15: files on the jvm and the order of saves

- wrong: `AtomicFile` (behind every session, update state, peer and secret chat file) wrote its
  temporary file with the default permissions (`rw-r--r--` under the usual umask), renamed it
  without an fsync, and when `renameTo` failed deleted the file and renamed again; the temporary
  file had one fixed name, so two storages of one file shared it (the second rename then failed
  and deleted the good file). `TelegramClient.persist` took its snapshot under the client lock and
  wrote it outside, so two saves could land oldest last. `androidUpdateStateStorage` was plaintext
- attack: another user of a desktop reads auth keys and secret chat keys; a crash between write
  and rename leaves an empty or partial file (a lost login) or, with the fallback, no file; an
  older snapshot written last puts a logged out login (keys, user) back on disk; a reader of the
  app's files gets the ids and access hashes of the joined channels next to an encrypted peer cache
- fix: `AtomicFile` creates folders `rwx------` and a temporary file of its own random name per
  write `rw-------` (posix file systems), writes it, `force(true)` (fsync), and replaces the file
  with `Files.move(ATOMIC_MOVE)` (`REPLACE_EXISTING` only where an atomic move is not supported),
  deleting the temporary file if anything fails; a leftover of the old fixed name is deleted (it
  may hold an old copy with loose permissions). `persist` takes the snapshot inside `persistLock`,
  the lock of the storage's turn. `EncryptedUpdateStateStorage` (format of the session file, its
  own keystore key `ktproto-updates-<name>` on android) with `migratePlaintext`;
  `androidUpdateStateStorage(context, name, encrypted = true)` migrates the plaintext file of
  earlier versions on the first load. Miogram's account wipe deletes the new keystore key with the
  others (`AccountPaths.keyAliases`)
- why: owner-only at creation leaves no window, and a fresh name per write needs no deletion
  before the create (a stale file could have looser permissions or be shared). the folder is not
  fsynced after the rename: then a crash may bring back the old file, which is no worse than a save
  that did not happen, and opening a folder as a channel does not work everywhere. the update
  state is migrated, unlike the session: it holds no key and no login, a planted one costs a
  catch-up from a wrong point at most. rejected for the order of saves: a sequence number in the
  storage (every `SessionStorage` would need it)
- test: `AtomicFileTest` (session and secret chat files `rw-------`, a created folder `rwx------`,
  a world readable old file and an old fixed-name temporary file replaced by an owner-only file,
  20 concurrent writes through two writers of one file leave one whole file and no temporary
  file), `TelegramClientTest.twoSavesLandInTheOrderOfTheirSnapshots` (the first save blocks, the
  second waits for it; on 0.2.1 the saves would land as `[2, 1]`), `EncryptedUpdateStateStorageTest` (no
  access hash in the clear, tampering, another key and a renamed file load as no state, plaintext
  migrated only when asked). the fsync and the atomic move cannot be observed by a unit test

### L14: data leakage through `toString`

- wrong: the generator's hidden names missed `tmp_password`, `DataJSON.data` (payment
  credentials), `email_pattern`, `play_integrity_nonce` and, of the secret schema, `caption`,
  `file_name`, `first_name`, `last_name`, `title`, `address`, `lat`, `long` and `thumb`; bytes
  print their first 16 bytes in hex, so a secret thumbnail or a temporary password leaked its
  start. `ClientConfig`, `TransportProxy.MtProxy` / `Socks5` and `TelegramLink` are data classes and
  printed the api hash, the proxy secret and password, login codes, tokens and invite hashes
- attack: a reader of logs or crash reports, with `logRequestBodies` on or an app that logs these
  objects
- fix: the names above join the hidden list, and with them `venue_id`, `performer` and `waveform`
  (the rest of what a secret chat message carries besides its text). hand-written `toString`
  overrides: `ClientConfig` (`apiHash=<hidden>`), `MtProxy` (`secret`), `Socks5` (`password`), and
  `TelegramLink` `LoginCode`, `QrLogin`, `ContactToken`, `ChatInvite`, `ChatFolder`, `Conference`,
  `GiftCode`, `VideoChat.inviteHash`, `OAuth` (token and link), `MtProxy`, `SocksProxy.password`,
  `ConfirmPhone.hash`; equality stays the data class's
- why names rather than hiding every string and bytes field not known safe: that would hide
  usernames, error texts, type names, mime types, lang codes and device fields, and the body log
  would no longer show what was sent, which is what it is turned on for. the names apply in every
  schema, so an api `User` prints `firstName=<hidden>` as well: names and titles are personal data
  in a log too. the cost: a secret field under a new name needs its name added; a layer update
  should read the new string and bytes fields (NOTES "security review")
- test: `HiddenFieldsTest.temporaryPasswordsPaymentDataEmailPatternsAndIntegrityNoncesAreHidden`
  (`ktproto-api`), the contact names in `fileContentsAndReferencesAreHiddenPhonesMasked`,
  `SecretHiddenFieldsTest` (`ktproto-secret`: photo, document with file name and audio attribute,
  contact, geo point, venue), `SecretsInToStringTest` (`ktproto-client`: config, proxies, links).
  on 0.2.1 each of them would fail on its first assertion

### L16: supply chain

- wrong: `ci.yml` and `schema.yml` took their actions by tag and had no `permissions:` block, the
  wrapper had no `distributionSha256Sum`, there was no `gradle/verification-metadata.xml`
- attack: a moved tag or a compromised action, distribution or dependency runs in ci with the
  default token, or in every developer's build
- fix: actions by commit sha with the version in a comment, looked up on 10 november 2026 through
  the github api (`git/ref/tags/<tag>`, annotated tags dereferenced): `actions/checkout`
  `11d5960a…` (v4.4.0), `actions/setup-java` `cf277c60…` (v4.9.1), `gradle/actions/setup-gradle`
  `ed408507…` (v4.4.3), `actions/upload-artifact` `ea165f8d…` (v4.6.2), `actions/setup-python`
  `a26af69b…` (v5.6.0); `permissions: contents: read` at the top of both workflows (the
  integration job reads its credentials from secrets, which need no token permission); the
  wrapper's `distributionSha256Sum` from `https://services.gradle.org/distributions/gradle-9.8.2-bin.zip.sha256`;
  `gradle/verification-metadata.xml` with sha-256 sums generated by
  `./gradlew --write-verification-metadata sha256 help` (every resolvable configuration of every
  project, build-logic and the plugins). detached configurations, resolved only while a task runs,
  are not reached by `help`: the platform jars of `aapt2` (linux, macos, windows) were added by
  hand, each sha-256 computed from the download from dl.google.com whose sha1 equals the published
  `.sha1`
- why: the full ci run (`scripts/check-all.sh`: build, coverage, r8 probe) with
  `--write-verification-metadata` is too heavy for this 8 gb machine shared with four other builds;
  a dependency only a ci task resolves and that is still missing shows as a verification failure
  naming it, fixed by running that task with `--write-verification-metadata sha256`. in Miogram's
  composite build the root build's verification file applies (gradle ignores an included build's),
  so the app build is not affected
- test: none runs workflows here; the generated file was checked by a standalone build of the
  library with verification on (see verification)

## why

the review's findings; the decisions are in NOTES "security review"

## based on

- https://core.telegram.org/api/datacenter (migrations), https://core.telegram.org/api/qr-login
- https://docs.gradle.org/current/userguide/dependency_verification.html,
  https://docs.gradle.org/current/userguide/gradle_wrapper.html#sec:verification
- https://docs.github.com/en/actions/security-for-github-actions/security-guides/security-hardening-for-github-actions#using-third-party-actions

## verification

all through the serialized runner in `../ktproto-poc` (`/tmp/miogram-gradle.sh`, the library as
the included build `:ktproto`), on a machine shared with four other builds. test counts are read
from the junit xml files right after each run. the failures on 0.2.1 named above are read from the
old code, not run: the old tree is not built here

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests '*EncryptedSessionStorageTest' \
  --tests '*AtomicFileTest' --tests '*EncryptedUpdateStateStorageTest' --tests '*TelegramClientTest' \
  --tests '*QrLoginTest' --tests '*SecretsInToStringTest' --tests '*LinksTest' --tests '*PeerCacheTest' \
  --tests '*UpdatesManagerTest' :ktproto:ktproto-api:test --tests '*HiddenFieldsTest' :ktproto:ktproto-secret:test \
  :ktproto:ktproto-android:testDebugUnitTest :data:ktproto:testDebugUnitTest :app:compileSandboxDebugKotlin
ktproto-client 92 tests 0 failed; ktproto-api 5 tests 0 failed; ktproto-secret 7 tests 0 failed;
ktproto-android 7 tests 0 failed
:data:ktproto 264 tests 9 failed (all of SecretChatsRepositoryTest, StoriesRepositoryTest.listsStoreActionsUpdatesAndReferences)
:app:processSandboxDebugGoogleServices: No matching client found for package name 'app.miogram.sandbox'
```

the 9 failures were this change: updates after a `PHONE_MIGRATE` login never arrived, because the
session of the new home dc was opened before the switch and not followed (fixed with
`followHome`, see L7). the app's compile stopped at its `google-services.json`, which has no
client for the sandbox package on this machine, before the kotlin compile; Miogram's only change
(a keystore alias in `AccountPaths.keyAliases`) is a string in a list

after the temporary file of its own name per write (`AtomicFile`):

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests '*AtomicFileTest' \
  --tests '*EncryptedSessionStorageTest' --tests '*EncryptedUpdateStateStorageTest' --tests '*SecretsInToStringTest' \
  --tests '*TelegramClientTest' --tests '*QrLoginTest' --tests '*PeerCacheTest' --tests '*SecretChatStorageTest' \
  --tests '*LinksTest' :data:ktproto:testDebugUnitTest --tests '*SecretChatsRepositoryTest' --tests '*StoriesRepositoryTest'
AtomicFileTest 3, EncryptedSessionStorageTest 8, EncryptedUpdateStateStorageTest 2, LinksTest 4, PeerCacheTest 9,
QrLoginTest 5, SecretsInToStringTest 2, TelegramClientTest 26, SecretChatStorageTest 5: 0 failed
```

`StoredSaltTest.staleStoredSaltIsReplacedAndSaved` then failed in another agent's run: the test
closed its second client after the first of three salt saves (new salt, old future salts) and the
third client started with an old future salt; slower, synced saves made that race show. it now
waits for the last save (the future salts of `get_future_salts`). an fsync costs about 6 ms here
(a 2000 byte file, 50 writes: `force(true)` 6.37 ms a write, without it 0.44 ms)

after `followHome`:

```
/tmp/miogram-gradle.sh --continue :ktproto:ktproto-client:test --tests '*TelegramClientTest' --tests '*QrLoginTest' \
  --tests '*StoredSaltTest' --tests '*PerfectForwardSecrecyTest' --tests '*UpdatesManagerTest' :data:ktproto:testDebugUnitTest
TelegramClientTest 26, QrLoginTest 5, StoredSaltTest 6, PerfectForwardSecrecyTest 4, UpdatesManagerTest 33: 0 failed
:data:ktproto 264 tests 1 failed (SecretChatsRepositoryTest.aRestartKeepsTheChatAndItsMessages, 90 s timeout)

/tmp/miogram-gradle.sh --continue :data:ktproto:testDebugUnitTest --tests '*SecretChatsRepositoryTest'
BUILD SUCCESSFUL in 1m 37s
SecretChatsRepositoryTest 8 tests 0 failed (aRestartKeepsTheChatAndItsMessages 1.563 s)
```

the restart test's timeout came in the run during which the gradle daemon was swapped out and
stalled for 14 minutes; alone it passed. `StoredSaltTest`, `AtomicFileTest` and `PushTest` (13)
passed once more on their own

dependency verification, the library as the root build:

```
/tmp/miogram-gradle.sh -p /Users/ian/miogram/ktproto --no-configuration-cache --write-verification-metadata sha256 help
BUILD SUCCESSFUL in 1m 15s
(gradle/verification-metadata.xml: 275 components; aapt2 9.5.0-16666295 added by hand: 276)

/tmp/miogram-gradle.sh -p /Users/ian/miogram/ktproto --no-configuration-cache :ktproto-android:assembleDebug \
  :ktproto-client:compileTestKotlin :build-logic:compileKotlin
BUILD SUCCESSFUL in 45s
```

`assembleDebug` compiles the library's resources with aapt2, so the hand-added macos jar was
checked; the linux one is checked by the first ci run. `scripts/check-all.sh` (r8 probe, lint,
kover) did not run here

## addendum

- Miogram's `LogRedaction` (`data/common`, the protocol log's last pass) hides the names added to
  the generator here: `tmp_password`, `play_integrity_nonce`, `lat`, `long`, `venue_id`, `thumb`,
  `waveform` as values, and `email_pattern`, `data`, `caption`, `file_name`, `first_name`,
  `last_name`, `title`, `address`, `performer` as free text (up to the next `, name=`), in both
  spellings. `LogRedactionTest.paymentDataNamesPlacesAndSecretChatMediaAreHidden` covers them; the
  expectations with `title=friends` and `firstName=Ann` / `a` now read `<hidden>`
- AGENTS.md: the map names the encrypted `androidUpdateStateStorage`; a new recipe "bump a
  dependency or plugin" regenerates `gradle/verification-metadata.xml`
  (`--write-verification-metadata sha256 help` plus the aapt2 jars by hand) and the wrapper's
  `distributionSha256Sum`

```
/tmp/miogram-gradle.sh :app:testProdDebugUnitTest --tests '*LogRedactionTest'
BUILD SUCCESSFUL in 1m 28s
LogRedactionTest 8 tests 0 failed
```

that run compiled Miogram's `:app` (prod debug), with the `AccountPaths.keyAliases` change; the
sandbox flavor's `google-services.json` client is still missing on this machine

## left

- a secret field under a new name in a later layer needs its name in the generator's list and in
  Miogram's `LogRedaction`
- `scripts/check-all.sh --no-integration` with the verification file in place: a dependency only
  a ci task resolves (lint, the r8 probe, kover reports) and still missing would show there; add it
  with that task and `--write-verification-metadata sha256`
