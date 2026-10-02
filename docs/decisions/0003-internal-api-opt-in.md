# ADR 0003. Opt-in marker for cross-module internals

## Status

Accepted.

## Context

Kotlin `internal` visibility is per module. Lower layers (crypto, transport framing, session
internals) must be visible to the other ktproto modules, but they are not meant for application
code. The public API should stay small.

## Decision

`cn.ellerotta.ktproto.InternalKtprotoApi` is a `@RequiresOptIn(level = ERROR)` annotation.
Declarations that are public only for other ktproto modules carry it. The
`ktproto.kotlin-library` convention plugin opts in for every module of this repository. An
application that wants to use such a declaration has to opt in explicitly.

Plain `internal` is still the default for anything used inside a single module.

## Consequences

- The application-facing API is visible at a glance: everything without the marker.
- The marker has no runtime cost (binary retention only) and does not affect R8.
