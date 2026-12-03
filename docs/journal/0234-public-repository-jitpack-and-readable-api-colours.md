# 0234. the public repository: jitpack, the installation guide, readable api colours

## what

- the owner made github.com/Miogram/ktproto public (3 december 2026)
- jitpack: `jitpack.yml` (openjdk 17, the android 37 platform, `./gradlew publishToMavenLocal`). on jitpack (`JITPACK=true`)
  `ktproto.publishing` names every publication `com.github.Miogram.ktproto:<module>:<VERSION>` (from jitpack's `GROUP`,
  `ARTIFACT` and `VERSION`), so the poms, the module metadata and the bom's constraints point at jitpack's coordinates;
  the javadoc jars are empty there (jitpack's time limit; the api reference is on the docs site); the sources jars are the
  plain sources when `python3` is not on the path (`Jitpack.kt`, `StripCommentsTask.kt`)
- the installation guide for a public repository: jitpack first (no account or token, `exclusiveContent` for
  `com.github.Miogram.ktproto`), github packages second (a token with `read:packages` even for public packages), maven
  central "not yet", an included build from source fourth; the dependency and catalog snippets per repository. the lan
  forgejo registry and the "if the repository goes public" section are gone from the guides, README, the home page,
  getting started and the mirror readme
- `ktproto.forgejo.url` (the lan address) left `gradle.properties`; a maintainer sets it in `~/.gradle/gradle.properties`
  or the environment, without it the build has no forgejo repository. the mirror script's step that removed it is gone
- the tester's handle and the `.qa/jele-*` paths in journals 0218, 0223, 0224, 0226, 0227 and `UploadPaceTest` now say
  "the tester" (the git history keeps them)
- the api reference in light mode: dokka colours a module's brief with `--color-background-nav` (its dark nav bar), which
  the theme had set to the light surface, so the "all modules" descriptions were pale grey on white and inline code
  vanished with them. the theme no longer remaps the nav variables and sets the brief to `on-surface-variant` and inline
  code to `on-surface` in both themes; the nav icons, white glyphs for dokka's dark bar, are inverted on the light bar

## why

the owner: "refine the installation#repositories for a public repo", and the api reference's module list was unreadable
in light mode (firefox on linux)

## based on

- https://jitpack.io/docs/BUILDING/ (environment variables, `jitpack.yml`)
- https://jitpack.io/docs/BUILDING/#multi-module-projects
- https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry
- https://www.w3.org/TR/WCAG21/#contrast-minimum

## verification

```
JITPACK=true GROUP=com.github.Miogram ARTIFACT=ktproto VERSION=jitpacktest ./gradlew publishToMavenLocal --no-configuration-cache --max-workers=2
BUILD SUCCESSFUL in 1m 33s
~/.m2/repository/com/github/Miogram/ktproto/: ktproto-android, -api, -bom, -client, -core, -crypto, -mtproto, -secret,
-session, -testing, -transport; every pom's group com.github.Miogram.ktproto, its ktproto dependencies
com.github.Miogram.ktproto:<module>:jitpacktest, the bom's ten constraints likewise, the .module files too;
javadoc jars empty (manifest only)

a consumer with mavenLocal limited to com.github.Miogram.ktproto, platform(ktproto-bom:jitpacktest), ktproto-client
and ktproto-testing: ./gradlew run
consumer ok: ktproto 0.4.7-cc0d08c-dirty, layer 229, dc 2, user 2234

./gradlew :dokkaGeneratePublicationHtml, then chromium and firefox (playwright), contrast of the first module brief
and its inline code against their backgrounds:
before: pale text on white (screenshots before-modules-*)
chromium light {"brief":"8.91","code":"14.07"}   chromium dark {"brief":"10.92","code":"11.09"}
firefox light  {"brief":"8.91","code":"14.07"}   firefox dark  {"brief":"10.92","code":"11.09"}

node node_modules/vitepress/bin/vitepress.js build .   (docs-site)
build complete
```

## left

- jitpack's own build of a pushed commit is not checked yet (`https://jitpack.io/com/github/Miogram/ktproto/<sha>/build.log`):
  whether its image has the android sdk tools, platform 37 and `python3`
- `.forgejo/workflows/ci.yml` names the lan forgejo address, the ci user and a path on the build pc
