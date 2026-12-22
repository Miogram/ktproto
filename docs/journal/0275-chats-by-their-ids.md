# 0275. chats by their ids

## what

- `parseTelegramLink` reads `tg://openmessage?user_id=` or `?chat_id=`, with `message_id` and `account_user_id`, as
  `TelegramLink.OpenChat`: a chat the user already has by its bare id, at a message, in one of the device's accounts

## why

a tester's phone opened `tg://openmessage?chat_id=...&account_user_id=...` with an app on this library, and it was no link it knew.
the links page (https://core.telegram.org/api/links) does not have it, telegram android takes it (`LaunchActivity.handleIntent`):
`user_id` wins over `chat_id`, a message id that is no number is left out, and `account_user_id` picks the account when it is logged
in on the device

## decisions

- `chat_id` does not say whether it is a basic group's or a channel's: telegram android has one id space for both, so the link
  keeps the number and the client looks in what it knows
- an id that is not a positive number is no link, `-100...` of the bot api included: telegram android does not take it either

## verification

- `LinksTest`: the three forms, a message id that is no number, and three that are no links

## left

nothing
