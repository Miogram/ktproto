# schema

TL schemas downloaded by `scripts/update-schema.py`. never edit these files by hand; re-run the
script to update them

| File | Source | Notes |
|------|--------|-------|
| `api.tl` | https://core.telegram.org/schema, or the url in `source.txt` | Telegram API, first lines record the source and `// LAYER N` |
| `mtproto.tl` | https://core.telegram.org/schema/mtproto | MTProto service schema |
| `secret.tl` | https://core.telegram.org/schema/end-to-end | end-to-end schema of secret chats, flattened: older forms of a constructor carry their layer (`decryptedMessage45`), group call types left out, `// LAYER N` the newest secret chat layer |
| `source.txt` | | pinned url of `api.tl` while its layer is not on core.telegram.org; delete it once it is |

```
scripts/update-schema.py --source-file schema/source.txt
```

the code generator in `build-logic` reads these files at build time
