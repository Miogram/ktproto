# schema

TL schemas downloaded by `scripts/update-schema.py`. never edit these files by hand; re-run the
script to update them. `legacy.tl` is the exception: lines copied from an earlier layer's `api.tl`

| File | Source | Notes |
|------|--------|-------|
| `api.tl` | https://core.telegram.org/schema, or the url in `source.txt` | Telegram API, first lines record the source and `// LAYER N` |
| `mtproto.tl` | https://core.telegram.org/schema/mtproto | MTProto service schema |
| `secret.tl` | https://core.telegram.org/schema/end-to-end | end-to-end schema of secret chats, flattened: older forms of a constructor carry their layer (`decryptedMessage45`), group call types left out, `// LAYER N` the newest secret chat layer |
| `legacy.tl` | earlier layers' `api.tl`, by hand | constructors of earlier layers that stored bytes may still hold; each decodes as the current constructor of its name, which the generator checks reads its bytes exactly (only fields behind flags added) |
| `source.txt` | | pinned url of `api.tl` while its layer is not on core.telegram.org; delete it once it is |

```
scripts/update-schema.py --source-file schema/source.txt
```

the code generator in `build-logic` reads these files at build time
