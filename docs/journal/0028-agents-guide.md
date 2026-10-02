# 0028. agents guide

## what

- `AGENTS.md` at the root: hard rules (credentials, commits, no tool attribution, security
  checks, tree shaking, generated code, explicit api, docs), setup and commands, the module map,
  the client in one paragraph, recipes (schema update, client feature, security check, decision
  record), known traps and next steps with what done means
- next steps, verified against the code: update gap recovery (`ClientEvent.UpdatesGap` is only
  emitted), file uploads (none), the blocked real login test, qr login, media dcs and cdn,
  publishing, branch coverage, the server salt, a schema check job, multiplatform only on request

## why

contributors, including automated ones, kept needing the same rules and context that were
spread over NOTES, PLAN, the journal and commit history

## verification

- every function, flag and file named in `AGENTS.md` was checked in the tree (`constantTimeEquals`,
  `logRequestBodies`, `FakeTelegramServer.push` and `dropConnections`, `allWarningsAsErrors`,
  `scripts/*`, adr headings, commit scopes from `git log`)
