# 0005. download the TL schemas from core.telegram.org

## what

`scripts/update-schema.py` downloads https://core.telegram.org/schema and
https://core.telegram.org/schema/mtproto, takes the `<pre>` block that contains the schema,
removes the HTML links, unescapes entities and writes `schema/api.tl` and `schema/mtproto.tl`
The layer number printed on the API page ("Layer 225") is stored as a `// LAYER 225` header, so
the generator can emit the `LAYER` constant without a hand-written number

## why

the task forbids hand-copying the schema. fetching the official pages and generating code from
them keeps constructor numbers and layouts identical to the published schema

## based on

- https://core.telegram.org/schema (current API schema, Layer 225 on 2026-10-02)
- https://core.telegram.org/schema/mtproto (current MTProto schema)

## verification

```
scripts/update-schema.py
api.tl: 2976 lines from https://core.telegram.org/schema
mtproto.tl: 83 lines from https://core.telegram.org/schema/mtproto
```

every non-empty, non-comment line of both files ends with `;` (checked with a small survey
script that also listed every type reference form, used to scope the parser)

## left

nothing; re-run the script to move to a new layer
