# 0013. extend the proof-of-concept plan with media features

## what

- M7 now also covers file downloads (chunked `upload.getFile`, `FILE_MIGRATE_X` with exported
  authorizations, media DC sessions, progress as a `Flow`) and a profile photo helper
- M11 now asks for profile photos in the dialogs list, chat history, sending to any dialog,
  downloading photos and documents from messages, an own profile screen and log out
- the app uses the owner's theme files: `MioTheme`, `Shapes`/`MioShapes`, `Typography` with
  Google Sans Flex and the downloadable font certificates

## why

requested by the repository owner, to show that the library handles real media traffic and
cross-DC file access, not only text RPCs

## based on

- https://core.telegram.org/api/files (`upload.getFile`, `FILE_MIGRATE_X`, chunk limits)
- https://core.telegram.org/api/datacenter (authorization transfer, media DC sessions)

## verification

plan only

## left

implementation in M7 and M11
