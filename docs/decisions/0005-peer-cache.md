# ADR 0005. an optional peer cache fed by field interfaces

## status

accepted

## context

every call that names a user or a channel needs its access hash
(https://core.telegram.org/api/peers). apps kept their own map from ids to hashes, lost it on a
restart and used `accessHash ?: 0` for [min](https://core.telegram.org/api/min) users and
channels, which telegram rejects. the hashes come with the `users` and `chats` of almost every
result, so a cache has to read those fields from results of any type. a `when` over every
result type would keep the whole schema in every app (ADR 0002, AGENTS.md hard rule 5)

## decision

- the generator makes constructors with a required `users:Vector<User>`,
  `chats:Vector<Chat>` or `messages:Vector<Message>` field implement `WithUsers`, `WithChats` or
  `WithMessages`. the cache casts a result to these interfaces, plus a few explicit types
  (`Updates`, `UpdatesCombined`, `auth.authorization`, a plain `Vector<User>`)
- `PeerCache` lives in `ktproto-client` outside `TelegramClient`, like `UpdatesManager`. it
  reads rpc results through the internal result hook and updates through `UpdatesManager.events`
  (or `updates()` without a manager). an app that never creates one keeps none of it
- min rules from the `user` and `channel` constructor pages: a min access hash never replaces a
  full one, and min constructors do not change the username or phone of a full entry. a peer
  without a full hash is addressed with `input*FromMessage` from the newest message it was seen
  in (as sender or forward source) whose chat has a full hash; otherwise the lookup is null,
  never a guessed hash
- the cache is account scoped: it stores the owner's user id, answers nothing for another
  logged in user, and clears itself (and its storage) on `ClientEvent.AuthorizationChanged`
  with null or a different user
- storage is a byte blob (`PeerStorage`) in a versioned `TlWriter` format, saved at most once a
  second and on `close`. on android `androidPeerStorage` encrypts it with aes-256-gcm under a
  keystore key, because it holds usernames and phone numbers of contacts

## consequences

- an app without a `PeerCache` keeps nothing of it: the r8 probe keeps the same 76 top-level
  api classes, the three interfaces are the only new generated classes (journal 0046)
- a result field with another name is not read unless an interface is added for it: the
  `new_messages` of differences give message contexts only through `UpdatesManager` events
  (their `users` and `chats` are read either way), `participants` of chat invites not at all
- the cache grows with every peer the account sees; there is no eviction
