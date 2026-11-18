# 0184. maven local only for the ktproto group

## what

- `samples/maven-consumer/settings.gradle.kts` takes `mavenLocal()` through `exclusiveContent`
  with `includeGroup("cn.ellerotta.ktproto")`: `cn.ellerotta.ktproto` comes only from maven local,
  and maven local gives nothing else
- README's install section shows the same filter for apps instead of a bare `mavenLocal()`
- review L24 ticked

## why

review L24 of 18 november 2026: the group resolved through `mavenLocal()` and then maven central
with no filter. the project is not published there, so whoever registers `cn.ellerotta.ktproto` on
central could serve a missing version or artifact, and anything dropped into `~/.m2` could stand in
for any other dependency

## based on

- https://docs.gradle.org/current/userguide/filtering_repository_content.html#declaring_content_exclusively_found_in_one_repository
- `docs/11-18-sec-review.md` L24

## verification

the consumer against the published 0.4.7 artifacts:

```
$ ./gradlew -p samples/maven-consumer run
> Task :run
consumer ok: ktproto 0.4.7-774c8cb, layer 229, dc 2, user 2234

BUILD SUCCESSFUL in 19s
```

no automated test: what the filter keeps out is a repository that is not there

## left

- nothing for L24
