#!/usr/bin/env python3
"""Summarise JUnit XML results of all modules (tests, skipped, failures) per module."""
import glob
import re
import sys

root = sys.argv[1] if len(sys.argv) > 1 else "."
totals = [0, 0, 0]
rows = {}
for path in sorted(glob.glob(f"{root}/**/build/test-results/**/*.xml", recursive=True)):
    module = path[len(root):].lstrip("/").split("/build/")[0]
    suite = path.split("/build/test-results/")[1].split("/")[0]
    text = open(path, encoding="utf-8").read()
    m = re.search(r'tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', text)
    if not m:
        continue
    key = f"{module} ({suite})"
    row = rows.setdefault(key, [0, 0, 0])
    values = (int(m[1]), int(m[2]), int(m[3]) + int(m[4]))
    for i in range(3):
        row[i] += values[i]
        totals[i] += values[i]
for key, (t, s, f) in rows.items():
    print(f"{key:45} tests {t:5}  skipped {s:3}  failed {f:3}")
print(f"{'TOTAL':45} tests {totals[0]:5}  skipped {totals[1]:3}  failed {totals[2]:3}")
sys.exit(1 if totals[2] else 0)
