#!/usr/bin/env python3
"""Download the current TL schemas from core.telegram.org into schema/.

The API schema page (https://core.telegram.org/schema) and the MTProto schema page
(https://core.telegram.org/schema/mtproto) show the schema as HTML inside a <pre> block.
This script extracts that block, strips the links, unescapes HTML entities and writes plain
TL files. The API layer number shown on the page is recorded in a `// LAYER N` header line,
which the code generator turns into the LAYER constant.

Usage: scripts/update-schema.py [output-dir]
"""
import html
import pathlib
import re
import sys
import urllib.request

SOURCES = {
    "api.tl": "https://core.telegram.org/schema",
    "mtproto.tl": "https://core.telegram.org/schema/mtproto",
}


def fetch(url: str) -> str:
    request = urllib.request.Request(url, headers={"User-Agent": "ktproto-schema-updater"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def extract_tl(page: str) -> str:
    match = re.search(r"<pre[^>]*>(.*?)</pre>", page, re.S)
    if not match:
        raise SystemExit("no <pre> block with the schema found")
    text = re.sub(r"<[^>]+>", "", match.group(1))
    text = html.unescape(text)
    lines = [line.rstrip() for line in text.splitlines()]
    return "\n".join(lines).strip() + "\n"


def extract_layer(page: str):
    match = re.search(r"Layer\s+(\d+)", page)
    return int(match.group(1)) if match else None


def main() -> None:
    out_dir = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "schema")
    out_dir.mkdir(parents=True, exist_ok=True)
    for name, url in SOURCES.items():
        page = fetch(url)
        tl = extract_tl(page)
        header = f"// Source: {url}\n"
        if name == "api.tl":
            layer = extract_layer(page)
            if layer is None:
                raise SystemExit("layer number not found on the API schema page")
            header += f"// LAYER {layer}\n"
        (out_dir / name).write_text(header + tl, encoding="utf-8")
        print(f"{name}: {len(tl.splitlines())} lines from {url}")


if __name__ == "__main__":
    main()
