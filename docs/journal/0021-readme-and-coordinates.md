# 0021. write the readme and set maven coordinates

## what

- readme with overview, modules, quick start, install, usage and links
- `group=cn.ellerotta.ktproto` and `version=0.1.0` in `gradle.properties`, so an app can use
  the library as an included build with `cn.ellerotta.ktproto:ktproto-android:0.1.0`

## why

the proof-of-concept app consumes the library through an included build

## verification

checked by the proof-of-concept build (journal of `ktproto-poc`)

## left

publishing to a maven repository
