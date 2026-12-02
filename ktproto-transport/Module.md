# Module ktproto-transport

[mtproto transports](https://core.telegram.org/mtproto/mtproto-transports) over tcp: the
abridged, intermediate and padded intermediate framings, transport obfuscation (on by default),
mtproxy secrets including fake tls, and socks5 proxies.

it depends on `ktproto-core` and `ktproto-crypto`; `ktproto-session` runs its sessions over it.

entry points for apps:

- `TransportOptions` and `TransportProtocol`: which framing a client uses and whether it is
  obfuscated, set through `ClientConfig.transport`
- `TransportProxy` and `MtProxySecret`: an mtproxy or socks5 proxy for `TelegramClient.useProxy`
- `TransportClosedException`: the connection ended

the codec, the tcp and obfuscated connections and the proxy handshakes are
`@InternalKtprotoApi`: other ktproto modules use them, apps should not.

an app never needs this module as a direct dependency; `ktproto-client` exposes it.

# Package cn.ellerotta.ktproto.transport

transport framing (`TransportCodec`, quick acks and transport errors such as `-404`), tcp
connections with ipv4 and ipv6 literals, aes-256-ctr obfuscation, mtproxy (plain, padded and
fake tls secrets) and socks5.
