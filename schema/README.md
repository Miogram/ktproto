# schema

TL schemas downloaded from core.telegram.org by `scripts/update-schema.py`. never edit these
files by hand; re-run the script to update them

| File | Source | Notes |
|------|--------|-------|
| `api.tl` | https://core.telegram.org/schema | Telegram API, first lines record the source and `// LAYER N` |
| `mtproto.tl` | https://core.telegram.org/schema/mtproto | MTProto service schema |

the code generator in `build-logic` reads these files at build time
