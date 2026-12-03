---
layout: home

hero:
  name: ktproto
  text: telegram's mtproto 2.0 in pure kotlin
  tagline: a client library for android and the jvm. coroutines from the socket up, every check of the security guidelines, and generated code that r8 shakes down to the calls your app makes
  actions:
    - theme: brand
      text: get started
      link: /guide/getting-started
    - theme: alt
      text: api reference
      link: /api/index.html
      target: _self

features:
  - title: the whole api, typed
    details: one kotlin class per constructor and method of the current tl layer, decoded without a registry or reflection. a newer layer's message costs only itself, not the page it came in
    link: /guide/layer-upgrades
  - title: tree-shakeable by design
    details: no global constructor map and no static initializers, so r8 keeps only what the app calls. no consumer proguard rules to maintain
    link: /guide/r8
  - title: a session you can trust
    details: auth key exchange with every check telegram asks for, perfect forward secrecy with temporary keys on by default, constant-time comparisons
    link: /guide/sessions-and-dcs
  - title: updates without gaps
    details: pts, qts and seq tracking with getDifference and channel catch-up, a saved state that resumes after a restart, and a peer cache that follows the min rules
    link: /guide/architecture
  - title: files at the speed of the link
    details: parallel parts over dedicated file sessions on the dc's media address, resumable uploads and downloads, cdn redirects with hash checks
    link: /guide/files
  - title: tests without telegram
    details: ktproto-testing runs fake data centers on loopback, with logins, migrations, updates, files and secret chats, for your app's own tests
    link: /guide/testing
---

<div class="ktproto-install vp-doc">

## add it to a project

ktproto is open source and builds on [jitpack](https://jitpack.io/#Miogram/ktproto) from every tag, with a bom so every module has one version: add `maven("https://jitpack.io")` for the group `com.github.Miogram.ktproto` as [installation](/guide/installation#repositories) shows, no account or token needed.

::: code-group

```kotlin [build.gradle.kts]
dependencies {
    implementation(platform("com.github.Miogram.ktproto:ktproto-bom:v@VERSION@"))
    implementation("com.github.Miogram.ktproto:ktproto-android")   // or ktproto-client on the jvm
    testImplementation("com.github.Miogram.ktproto:ktproto-testing")
}
```

```toml [libs.versions.toml]
[versions]
ktproto = "v@VERSION@"

[libraries]
ktproto-bom = { module = "com.github.Miogram.ktproto:ktproto-bom", version.ref = "ktproto" }
ktproto-android = { module = "com.github.Miogram.ktproto:ktproto-android" }
ktproto-client = { module = "com.github.Miogram.ktproto:ktproto-client" }
ktproto-testing = { module = "com.github.Miogram.ktproto:ktproto-testing" }
```

:::

</div>
