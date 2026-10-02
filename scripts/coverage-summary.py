#!/usr/bin/env python3
"""prints line and branch coverage per package from the aggregated kover xml report"""
import pathlib
import sys
import xml.etree.ElementTree as ET

report = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "build/reports/kover/report.xml")
root = ET.parse(report).getroot()

def counters(node):
    out = {}
    for c in node.findall("counter"):
        missed, covered = int(c.get("missed")), int(c.get("covered"))
        out[c.get("type")] = (covered, missed + covered)
    return out

def pct(pair):
    covered, total = pair
    return f"{100.0 * covered / total:5.1f}% ({covered}/{total})" if total else "  n/a"

for package in sorted(root.findall("package"), key=lambda p: p.get("name")):
    c = counters(package)
    print(f"{package.get('name').replace('/', '.'):45} lines {pct(c.get('LINE', (0, 0)))}  branches {pct(c.get('BRANCH', (0, 0)))}")
total = counters(root)
print(f"{'TOTAL':45} lines {pct(total.get('LINE', (0, 0)))}  branches {pct(total.get('BRANCH', (0, 0)))}")
