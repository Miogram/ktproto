# 0007. generate the MTProto service schema module

## what

new module `ktproto-mtproto` applies `ktproto.tl-schema` to `schema/mtproto.tl` with base package
`cn.ellerotta.ktproto.mtproto`. result: 33 constructors and 9 functions; 4 skipped
(`gzip_packed`, `rpc_result`, `msg_container`, `msg_copy`) because they use `Object`

tests:

- `GeneratedRoundTripTest`: every generated constructor and function (minimal and full sample)
  is serialized, decoded with its type decoder and compared (`equals`, `hashCode`, `toString`
  and bytes)
- `AuthKeySampleGoldenTest`: the bodies of `req_pq_multi`, `resPQ`, `p_q_inner_data_dc`,
  `req_DH_params`, `server_DH_params_ok`, `server_DH_inner_data`, `client_DH_inner_data`,
  `set_client_DH_params` and `dh_gen_ok` from the official sample are compared byte for byte

## why

the handshake and the encrypted session need these types; golden data from the docs proves the
generated layout matches the official serialization

## based on

- https://core.telegram.org/schema/mtproto
- https://core.telegram.org/mtproto/samples-auth_key

## verification

```
./gradlew :ktproto-mtproto:test
BUILD SUCCESSFUL in 23s
ktproto-mtproto (test)   tests 8  skipped 0  failed 0
```

a first run failed in `reqDhParams` because the test used offsets from the sample table, which
count the 20-byte plain message header; the test was corrected to body offsets (52 for the key
fingerprint). the generated code was right

## left

hand-written handling of `rpc_result`, containers and `gzip_packed` in the session (M6)
