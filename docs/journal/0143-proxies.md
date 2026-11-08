# 0143. proxies: mtproxy, fake tls and socks5

## what

- `TransportOptions.proxy`: `TransportProxy.MtProxy(host, port, secret)` or
  `TransportProxy.Socks5(host, port, username, password)`
- `MtProxySecret.parse`: hex or base64url; 16 bytes, `dd` + 16 (padded intermediate), `ee` + 16 +
  domain (fake tls)
- `MtProtoTransport.connect(..., dcId)`: through an mtproxy the obfuscation init carries the
  handshake dc id and its keys are hashed with the secret; `dd` and `ee` use padded intermediate;
  `ee` wraps everything in fake tls (`FakeTlsConnection`: telegram android's client hello with
  grease, x25519 and ml-kem shaped keys and ech, signed with hmac-sha256 and the time, the server
  answer checked, records of at most 2878 bytes). through socks5 the handshake (no auth or
  username/password, `CONNECT` by ip or name) comes before the mtproto transport
- `TelegramClient.useProxy(proxy)` and `proxy`: new connections read the transport of the moment,
  open ones (cdn too) are replaced at once; through an mtproxy one address per handshake dc id is
  dialed
- `TelegramClient.pingProxy(proxy)`: a new connection through the proxy to the home dc and an
  unencrypted `req_pq_multi`, its time in ms
- ktproto-testing: `FakeSocks5Proxy`

## why

the app's proxy settings (miogram journal 0573). until now only `ObfuscatedConnection` took a
secret and nothing used it

## based on

- https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation
- https://core.telegram.org/api/links#proxy-links
- https://www.rfc-editor.org/rfc/rfc1928, https://www.rfc-editor.org/rfc/rfc1929
- telegram android `tgnet/ConnectionSocket.cpp`, `TLSHello.cpp`, `Connection.cpp`

## verification

not run (the app's tree is shared and built by someone else). tests written:
`ktproto-transport` `ProxyTransportTest`, `ktproto-client` `ProxyTest`

## left

- fake tls is checked against the test's own server side only, not a real `ee` proxy
- `initConnection.proxy` (`inputClientProxy`) is not sent
- the changelog line is in the app's report, not written here
