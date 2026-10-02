# Testing

How to run every test suite and what each one covers.

All commands are run from the repository root. On a memory constrained machine wrap them in
`systemd-run --user --scope -q -p MemoryMax=6G -p MemorySwapMax=2G`.

## Unit tests

```
./gradlew test
```

Runs the JUnit Platform tests of every module. Results are written to
`<module>/build/test-results/test/` and `<module>/build/reports/tests/test/index.html`.
