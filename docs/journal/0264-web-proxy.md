# 0264. web proxy

## what

- transport: `TransportProxy.Web(host, path, secret)`, a WEB proxy: an mtproxy whose connections travel as logical
  streams of one carrier session to an https relay. `Web.parse(address, secret)` takes `host` or `host/path` (an
  `https://` in front and one `/` at the end dropped, the host lower cased, an internationalized one in its ascii form)
  and refuses ports, user info, queries, single labels, ip addresses in any spelling (`127.1`, `0x7f.1`) and paths
  outside `[A-Za-z0-9][A-Za-z0-9_-]*` segments of 128 characters in all; the secret is a plain 16 byte one or `dd` and
  16 bytes, kept as lower case hex, and an `ee` secret is refused (the relay adds no tls). the port is always 443
- transport: `WebProxyBridge.of(proxy)`, the bridge page's url `https://host/[path/]?bridge=<capability>` and its one
  origin; the capability is base64url of an hmac-sha256 under the secret's bytes (the `dd` byte kept) over the
  protocol's frozen v1 context with the host, or its v2 context with host and path. the page never sees the secret
- transport: `WebFrames`, the shared frame codec (OPEN, DATA, CLOSE, WINDOW, PING, PONG, HELLO, WELCOME, BYE; big endian
  `type | stream_id:u24 | length:u32`): a message of one or more whole frames, at most 4096, payloads up to 1 mib,
  each type's stream and payload shape checked, anything else a `WebProxyProtocolException`
- transport: `WebProxyTunnel`, the process's WEB proxy over a pluggable carrier (`WebProxyCarriers.open(bridge,
  listener)` → `WebProxyCarrier.send(frames)` / `close()`, `WebProxyCarrierListener.onMessage(frames)` /
  `onFailure(reason)`); the app's hidden web view is one. `open(proxy)` returns a `Connection` per mtproto connection:
  a new never reused stream id and its OPEN, on the one carrier, which starts (HELLO, then WELCOME within
  `startupMillis`) when there is none or it belongs to another proxy. per stream 4 mib of credit each way: a write goes
  out in DATA of 64 kib at most and waits for the relay's WINDOW (a stall of 30 s closes the stream), the reader hands
  credit back in steps of 256 kib as it takes the bytes, DATA past the window is a protocol error. CLOSE is an abort:
  what was queued is dropped. the last 4096 closed ids are kept, so DATA, WINDOW and CLOSE still in flight for them are
  dropped; a frame for an id never opened, an OPEN, HELLO or PONG from the relay, a second WELCOME or anything before
  it end the carrier, as do BYE and the carrier's `onFailure`, and every stream with it. PING is answered with its
  token. a failed start waits 2 s before the next, doubled up to 30 s, and the `state` (`Idle`, `Connecting`,
  `Connected`, `Failed` from the third failure in a row) is there for a settings screen; a carrier without streams for
  60 s closes. `start(proxy)` brings one up ahead of a connection, `stop()` ends it with its streams
- transport: `TransportOptions.webTunnel`; `MtProtoTransport.connect` with a WEB proxy opens a stream of it where it
  would open a socket and runs the same mtproxy obfuscation in it (the dc id in the init payload, padded intermediate
  for `dd`). without a tunnel the connection fails: no socket is opened in its place
- client: a WEB proxy dials one address per handshake dc id like an mtproxy; `pingProxy` refuses a WEB proxy, since a
  check would start the process's carrier
- client: `TelegramLink.WebProxy` from `https://t.me/webproxy?server=…&secret=…` and `tg://webproxy?…` (`host` read as
  an alias of `server`), the address checked; a base path link must carry the secret marked (base64url of 0x70 and the
  secret), an unmarked one is refused. `webProxyLink(proxy, direct)` makes both forms, a base path in the one `server`
  parameter as `%2F`
- testing: `FakeMtProxy` (an mtproxy on loopback that takes the obfuscation of its secret, reads the dc id and relays
  intermediate frames to the fake dcs) and `FakeWebProxyRelay` (the relay, its bridge page and the carrier played in
  memory: a carrier only for the bridge url of its capability, WELCOME for HELLO, a tcp connection to its backend per
  OPEN, credit both ways)
- calls are not part of it: a WEB proxy carries mtproto only, as the protocol says

## why

testers asked for the WEB proxy: an mtproxy reachable where mtproto, socks5 and mtproxy are blocked but https to a
site is not. the wire contract is open and client independent; the app needs the transport, its frames and the
multiplexer in the library and brings the carrier (a hidden web view)

## based on

- tproxy-server's PROTOCOL.md (bridge url, boundary, shared frames,
  stream lifecycle, limits)
- tproxy-server's BASE_PATH.md (base path, v2 context, marked link secret,
  the four capability vectors)
- tproxy-server's ANDROID.md (links, the `host` alias, hardening of the
  carrier)
- https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation

## verification

on the build pc:

```
/tmp/standalone-gradle.sh /Users/ian/miogram/wt/ktp-webproxy :ktproto-transport:test --tests 'cn.ellerotta.ktproto.transport.Web*' --tests 'cn.ellerotta.ktproto.transport.ProxyTransportTest' :ktproto-transport:animalsnifferMain :ktproto-testing:compileKotlin :ktproto-client:test --tests 'cn.ellerotta.ktproto.client.WebProxyTest' --tests 'cn.ellerotta.ktproto.client.LinksTest' --tests 'cn.ellerotta.ktproto.client.ProxyTest' --continue
BUILD SUCCESSFUL in 33s
ProxyTransportTest 10 tests 0 failed, WebFramesTest 3 0, WebProxyTest (transport) 6 0, WebProxyTunnelTest 15 0
LinksTest 5 0, ProxyTest 5 0, WebProxyTest (client) 5 0
```

## left

- the carrier itself (a hidden web view, its hardening, the page's init message and nonce) is the app's
- the relay's https and websocket carrier modes are the bridge page's business and invisible here; a real relay
  (`tproxy-server`) was not reached from these tests, only `FakeWebProxyRelay`
