# 0114. min peers named in messages, min users' photos

## what

- `PeerCache` remembers the message a min peer was seen in for every peer the message names, not
  only its sender and the forward's origin: the bot it came via (`via_bot_id`), the replied chat
  (`reply_to_peer_id`) and the origin of a reply from another chat (`reply_from.from_id`), users
  mentioned by name (`messageEntityMentionName`), a shared contact (`messageMediaContact.user_id`)
  and the users a service message adds or removes (`messageActionChatCreate`,
  `messageActionChatAddUser`, `messageActionChatDeleteUser`). such a user is then addressed as
  `inputUserFromMessage` / `inputPeerUserFromMessage` of that message
- `PeerCache.photoPeer(peer)`: the input peer for `inputPeerPhotoFileLocation`. a user known only
  as min gives `inputPeerUser` with its min access hash, the one place telegram accepts it; other
  peers are what `inputPeer` gives
- `FakeUpdates.groupMessage(..., mentions = ids)` mentions users by name, with them among the
  update's min users, and the fake's `seen` accepts a message that mentions the user, as the server
  does for `*FromMessage` peers

## why

Miogram (its journal 0440): tapping a mention by name of a group member who never wrote in a chat
the app had seen showed only a name. the mentioned user came as a min user, the cache knew no
message for it, `inputUser` was null and `users.getFullUser` was never sent; its profile photo
could not be downloaded either, since `inputPeer` had nothing to give for it

## based on

- https://core.telegram.org/api/min: "when a message mentioning (sender, forwarder or forwardee, et
  cetera) such a user or channel is found, the constructor must be associated with the message ID
  of the message and with the chat where the message was seen"; "users mentioned via
  messageEntityMentionName in a message can also be used"
- https://core.telegram.org/constructor/user, `access_hash`: with `min_access_hash` set "the
  related access_hash is only suitable to use in inputPeerPhotoFileLocation, to directly download
  the profile pictures of users, everywhere else a inputPeer*FromMessage constructor will have to be
  generated"
- tdlib `MessagesManager::get_message_user_ids` (sender, `via_bot_user_id`, forward info, the
  content's `get_message_content_min_user_ids`: text entities' mention names, a contact's user,
  chat create, add and delete users; the replied message's `get_min_user_ids`), registered by
  `UserManager::register_message_users` and used by `UserManager::get_input_user` as
  `inputUserFromMessage` while `is_min_access_hash`; profile photos are located with
  `u->access_hash` whatever its kind (`get_profile_photo(..., u->access_hash, ...)`)

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.PeerCacheTest'
tests="9" skipped="0" failures="0" errors="0"
./gradlew :ktproto-client:test :ktproto-testing:test
ktproto-client tests 148 skipped 0 failures 0 errors 0
ktproto-testing tests 12 skipped 0 failures 0 errors 0
```

`aMinUserMentionedByNameIsReachedThroughTheMentionItsPhotoByItsMinHash`: carol (503) only
mentioned by name in a supergroup message of 502 is `inputPeerUserFromMessage` and
`inputUserFromMessage` of that message, which the fake's `messages.getHistory` accepts; her and
502's photo peers are `inputPeerUser` with the min hash, a full user's is its full hash, the own
user `inputPeerSelf`, the group its channel, an unknown user none
