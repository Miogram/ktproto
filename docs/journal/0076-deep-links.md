# 0076. deep link parser

## what

`parseTelegramLink(url): TelegramLink?` in `ktproto-client` (`Links.kt`) reads every `tg:` and
`t.me` link type of the links page into a sealed `TelegramLink`, without the network:

- hosts `t.me`, `telegram.me`, `telegram.dog` (also with `www.`), with `http://`, `https://` or
  no scheme; `tg:path` and `tg://path`; the `#fragment` is dropped
- `<username>.t.me/...` becomes `t.me/<username>/...` unless the name is a single letter, `www`,
  not a valid username or one of the reserved names the page lists
- `t.me/<username>?...` and `tg://resolve?domain=<username>&...` go through the same parameter
  reader: `post` (message links with `thread`, `comment`, `single`, `t`, `task`, `option`),
  `story`, `album`, `collection`, `appname`, `startapp`, `attach`, `startattach` with `choose`,
  `game`, `ref`, `videochat` / `voicechat` / `livestream`, `boost`, `direct`, and otherwise a
  `Username` with `text`, `profile`, `start`, `startgroup`, `startchannel` and `admin`
- `t.me/<username>/<id>`, `/<thread>/<id>`, `/s/<id>`, `/s/live`, `/a/<id>`, `/c/<id>`,
  `/<app>`; `t.me/c/<channel>/<id>`, `/<thread>/<id>`, `t.me/c/<channel>?boost`
- `t.me/+<digits>` is a phone number, any other `t.me/+<hash>` an invite; `t.me/$<slug>` an
  invoice
- every other path and `tg:` type of the page: `joinchat`, `addstickers`, `addemoji`, `addlist`,
  `share` and `msg/url`, `msg_url`, `contact`, `m` / `message`, `call`, `boost`, `proxy`,
  `socks`, `addtheme`, `addstyle`, `bg` (image, solid, gradient, free-form and pattern
  wallpapers), `settings`, `stars`, `ton`, `contacts`, `new`, `chats`, `login` (code and qr
  token), `invoice`, `setlanguage`, `passport` and `domain=telegrampassport`, `confirmphone`,
  `premium_multigift`, `premium_offer`, `giftcode`, `nft`, `auction` / `stargift_auction`,
  `stars_topup`, `newbot`, `post`, `oauth` (with the link kept verbatim)

null for unknown and malformed links: a broken percent escape or invalid utf-8 anywhere, a
foreign host, a missing required parameter, bad ids, a non-positive `task`. a bad `start` or
`startgroup` (over 64 base64url characters), `t`, `thread`, `comment` or `option` only drops that
parameter. `tg://user`, `tg://emoji` and `tg://time` are null, the page says normal clients
ignore them

## why

the app has to open links from other apps and from messages; parsing them is protocol
knowledge shared by any client, so it lives in the library, outside `TelegramClient` and without
schema types, so apps that never read links keep none of it

text values (`text`, `name`) treat `+` as a space like form encoding does; other values keep
`+`, which separates `admin`, `choose` and `mode` words and can be part of a proxy secret

## based on

- https://core.telegram.org/api/links

## verification

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.LinksTest'
parsesEveryLinkForm() t.me/durov/42?option=%FF: expected Message(... option=null), got null
```

(the escape is broken, so the link is malformed; the case moved to the null list and a valid
escape with an invalid option took its place.) then:

```
./gradlew :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.LinksTest'
{'tests': '4', 'failures': '0', 'errors': '0', 'skipped': '0'}
scripts/check-all.sh --no-integration
BUILD SUCCESSFUL in 1m 37s
tree shaking: ok (build/reports/tree-shaking.md)
cn.ellerotta.ktproto.client                   lines  93.0% (2058/2213)  branches  71.1% (1636/2301)
TOTAL                                         lines  93.5% (3540/3785)  branches  72.4% (2351/3245)
ktproto-client (test)                         tests   112  skipped   0  failed   0
TOTAL                                         tests   275  skipped   2  failed   0
```

`LinksTest` has 157 link forms of the page with their expected values, 84 unknown or
malformed links, repeated parameters and 20000 random strings

## left

- the `me_url_prefix` domain of `help.getConfig` is not read; links on another host than the
  three of the page are null
- `tonsite://` and `.ton` links are not telegram links in this sense and stay null
- unknown `tg:` types are null; calling `help.getDeepLinkInfo` with their path is up to the app
- referral links in the `start={prefix}<referrer>` form need `starref_start_param_prefixes` from
  the client configuration and come out as a `Username` with `start`
