# 0095. pinned schema source, layer 229

## what

- `scripts/update-schema.py` has an explicit source for `api.tl`: core.telegram.org by default,
  `--url URL` for a raw `.tl` file (or a schema page), `--source-file schema/source.txt` for the
  url in that file (absent or empty means core.telegram.org). a raw file loses its comment lines
  and its `// LAYER N` line moves into the header, which records the source url and the layer.
  `--official-layer` prints the layer core.telegram.org publishes. `mtproto.tl` always comes from
  core.telegram.org
- `schema/source.txt` pins
  https://raw.githubusercontent.com/TGScheme/Schema/fc7c7cc0d15461fa70263a4f539a6037a15231d5/main_api.tl,
  and `schema/api.tl` is layer 229 from it
- `.github/workflows/schema.yml` downloads from the configured source, fails when it changed,
  fails when core.telegram.org publishes a layer newer than ours and warns when it publishes the
  pinned one, so the pin is dropped
- the recipe "update the tl schema" in `AGENTS.md`, NOTES "layer 229 is not on core.telegram.org"
  (the extra legacy constructors kept as published), `schema/README.md`

## why

telegram's apps speak layer 229 (rich messages, new keyboard buttons, join results) while
https://core.telegram.org/schema and https://core.telegram.org/api/layers still stop at 225. the
weekly check would flag a hand-copied file every week and the header would name the wrong source

## based on

- https://core.telegram.org/schema, https://core.telegram.org/api/layers
- https://github.com/TGScheme/Schema at commit `fc7c7cc0d15461fa70263a4f539a6037a15231d5`

## verification

```
scripts/update-schema.py
api.tl: layer 225, 2976 lines from https://core.telegram.org/schema
mtproto.tl: 83 lines from https://core.telegram.org/schema/mtproto
git diff --stat -- schema/            (empty: the default source reproduces the old files)
scripts/update-schema.py --official-layer
225
scripts/update-schema.py --source-file schema/source.txt
api.tl: layer 229, 3137 lines from https://raw.githubusercontent.com/TGScheme/Schema/fc7c7cc0d15461fa70263a4f539a6037a15231d5/main_api.tl
mtproto.tl: 83 lines from https://core.telegram.org/schema/mtproto
 schema/api.tl | 293 +++++++++++++++++++++++++++++++++++++++++++++-------------
```

a second run with the source file gives the same bytes. the workflow's layer step run by hand:
`ours=229 official=225`, no error. the workflow parses as yaml (5 steps)

```
./gradlew -p build-logic test build          BUILD SUCCESSFUL
./gradlew :ktproto-api:test
ktproto-api/build/reports/tl/tl-generation.txt:
schema: api.tl, layer: 229
constructors generated: 1663 of 1666
functions generated: 821 of 821
skipped:
```

the 3 constructors not generated are the runtime-handled `boolFalse`, `boolTrue` and `true`.
`ApiSchemaTest` still expected 225 (2 failures); fixed with the client in the next change

## left

- the library and the app build against 229 in the next changes
- drop `schema/source.txt` once core.telegram.org publishes layer 229
