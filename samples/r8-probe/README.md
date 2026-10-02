# r8-probe

an android app that calls exactly one api method (`help.getNearestDc`) through `TelegramClient`.
its release build runs r8 with `proguard-android-optimize.txt` and no extra keep rules, which
proves that unused schema classes are removed

```
./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
scripts/tree-shaking-report.py
```

the report is written to `build/reports/tree-shaking.md`
