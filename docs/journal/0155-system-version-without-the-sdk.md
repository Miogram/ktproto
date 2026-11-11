# 0155 the system version without the sdk

## asked

the owner: remove "sdk <sdk version>" from the devices list

## done

- `androidClientConfig` sends `system_version` as `Android <release>` (e.g. `Android 12`), was
  `Android 12 (sdk 32)`. telegram shows that string under every session in the devices list of
  all apps, so the sdk level showed there too
- an existing session shows the new string once it connects with this version, since each
  `initConnection` refreshes the authorization's details
- the sdk level stays where it helps: the app's device info and crash reports

## checks

- `:ktproto:ktproto-android:testDebugUnitTest` (no test pinned the old string)
