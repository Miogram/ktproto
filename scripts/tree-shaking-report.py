#!/usr/bin/env python3
"""reports which generated schema classes r8 kept in the r8-probe release build

run after: ./gradlew :samples:r8-probe:assembleRelease :samples:r8-probe:assembleDebug
"""
import pathlib
import re
import sys
import zipfile

root = pathlib.Path(__file__).resolve().parent.parent
mapping = root / "samples/r8-probe/build/outputs/mapping/release/mapping.txt"
classes_dir = root / "ktproto-api/build/classes/kotlin/main"
release_apk = root / "samples/r8-probe/build/outputs/apk/release/r8-probe-release.apk"
debug_apk = root / "samples/r8-probe/build/outputs/apk/debug/r8-probe-debug.apk"

def dex_size(apk):
    with zipfile.ZipFile(apk) as z:
        return sum(i.file_size for i in z.infolist() if i.filename.endswith(".dex"))

all_classes = sorted(
    str(p.relative_to(classes_dir)).replace("/", ".")[:-6]
    for p in classes_dir.rglob("*.class")
)
api_classes = [c for c in all_classes if c.startswith("cn.ellerotta.ktproto.api.")]
text = mapping.read_text()
# a class is in the dex under its own name, or merged into another class or inlined, where the mapping names its members
# with the class (`cn....GetNearestDc.decodeResult(...)`)
members = "\n".join(line for line in text.splitlines() if line.startswith(" "))
present = set(re.findall(r"^(\S+) -> \S+:$", text, re.M)) | set(
    re.findall(r"\b(cn\.ellerotta\.ktproto\.[\w.$]+)\.[\w$<>]+(?=\(| ->)", members)
)
kept = sorted(c for c in present if c.startswith("cn.ellerotta.ktproto.api."))
kept_secret = sorted(c for c in present if c.startswith("cn.ellerotta.ktproto.secret."))
top_level = lambda names: sorted({n.split("$")[0] for n in names})

lines = [
    "# tree-shaking report (r8-probe, calls only help.getNearestDc)",
    "",
    f"- generated api classes (incl. companions): {len(api_classes)}",
    f"- api classes kept by r8: {len(kept)}",
    f"- top-level api classes: {len(top_level(api_classes))} generated, {len(top_level(kept))} kept",
    f"- secret chat schema classes kept by r8: {len(kept_secret)}",
    f"- dex size: release {dex_size(release_apk):,} bytes, debug (no r8) {dex_size(debug_apk):,} bytes",
    f"- apk size: release {release_apk.stat().st_size:,} bytes, debug {debug_apk.stat().st_size:,} bytes",
    "",
    "kept top-level api classes:",
    "",
]
lines += [f"- `{c}`" for c in top_level(kept)]
checks = {
    "cn.ellerotta.ktproto.api.functions.help.GetNearestDc": True,
    "cn.ellerotta.ktproto.api.types.NearestDc": True,
    "cn.ellerotta.ktproto.api.functions.messages.SendMessage": False,
    "cn.ellerotta.ktproto.api.types.TypeMessage": False,
    "cn.ellerotta.ktproto.api.types.TypeUpdates": False,
    "cn.ellerotta.ktproto.api.functions.upload.GetFile": False,
    "cn.ellerotta.ktproto.api.types.Config": False,
}
lines += ["", "checks:", ""]
ok = True
if kept_secret:
    ok = False
    lines.append(f"- secret chat schema classes kept without secret chats in use: {len(kept_secret)} (UNEXPECTED)")
kept_set = set(top_level(kept))
for name, expected in checks.items():
    present = name in kept_set
    status = "ok" if present == expected else "UNEXPECTED"
    ok &= present == expected
    lines.append(f"- `{name}`: {'kept' if present else 'removed'} ({status})")
report = "\n".join(lines) + "\n"
out = root / "build/reports/tree-shaking.md"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(report)
print(report)
sys.exit(0 if ok else 1)
