# 0208. docs: an update state belongs to one login and has one writer

## what

- `docs/ARCHITECTURE.md`, updates: a paragraph after the writer's (journal 0200) says that an update state belongs to one
  login and has one writer in the process, one `UpdatesManager` on one client, and how the library keeps it so: the second
  client of a login cannot open a main session (`MainSessionTakenException`, journal 0201), a helper client with
  `ClientConfig.receiveUpdates` false is never the update target and refuses a manager (journal 0201), and the manager's
  writer is the only one that saves, clears or shows its storage (journal 0200); an app keeps one storage per login
- `docs/PROTOCOL.md`, `docs/TESTING.md` and the gap wait in `ARCHITECTURE.md` were brought up to date with each step
  (journals 0200 to 0207)

## why

the owner's report of 24 november 2026, recommendation 11: document the single writer once one client per account landed.
journal 0200 made the manager the storage's one writer, journal 0201 made a second client of a login impossible in the
process and gave helper clients no updates; this says it in one place

## based on

- journals 0200, 0201

## verification

documentation only; no build

## left

- nothing
