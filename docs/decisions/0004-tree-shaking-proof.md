# ADR 0004. prove tree shaking with a real r8 build

## status

accepted

## context

the task requires proof, from r8 output, that unused schema classes are removed

## decision

`samples/r8-probe` is a minimal android app that calls one method. its release build uses the
default optimizing proguard file and no keep rules for ktproto. `scripts/tree-shaking-report.py`
compares the generated api classes with the classes listed in r8's `mapping.txt` and compares
the dex size with the unminified debug build. the script fails if a class that must stay is
removed or a class that must go is kept

## consequences

- the proof runs as part of `scripts/check-all.sh`
- the report shows the fixed cost of the client: the `initConnection` wrappers and the `User`
  graph used by authorization transfer
