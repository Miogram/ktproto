# ADR 0003. opt-in marker for cross-module internals

## status

accepted

## context

kotlin `internal` visibility is per module. lower layers (crypto, transport framing, session
internals) must be visible to the other ktproto modules, but they are not meant for application
code. the public API should stay small

## decision

`cn.ellerotta.ktproto.InternalKtprotoApi` is a `@RequiresOptIn(level = ERROR)` annotation
Declarations that are public only for other ktproto modules carry it. the
`ktproto.kotlin-library` convention plugin opts in for every module of this repository. an
application that wants to use such a declaration has to opt in explicitly

plain `internal` is still the default for anything used inside a single module

## consequences

- the application-facing API is visible at a glance: everything without the marker
- the marker has no runtime cost (binary retention only) and does not affect R8
