#!/usr/bin/env python3
"""downloads the tl schemas into schema/

the api schema comes from core.telegram.org unless a pinned url is given, for a layer telegram
has not published there yet. the mtproto schema always comes from core.telegram.org. the first
lines of api.tl record the source url and the layer

usage:
  scripts/update-schema.py [output-dir]                       # core.telegram.org
  scripts/update-schema.py --url URL [output-dir]             # pinned raw tl file
  scripts/update-schema.py --source-file schema/source.txt    # pinned url from the file, if any
  scripts/update-schema.py --official-layer                   # print the layer on core.telegram.org
"""
import argparse
import html
import pathlib
import re
import urllib.request

OFFICIAL_API = "https://core.telegram.org/schema"
OFFICIAL_MTPROTO = "https://core.telegram.org/schema/mtproto"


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


def raw_tl(text: str):
    """a plain .tl file: comment lines dropped, the layer read from its `// LAYER N` line"""
    layer = None
    lines = []
    for line in text.splitlines():
        line = line.rstrip()
        if line.lstrip().startswith("//"):
            match = re.match(r"\s*//\s*LAYER\s+(\d+)", line)
            if match:
                layer = int(match.group(1))
            continue
        if not line and lines and not lines[-1]:
            continue
        lines.append(line)
    return "\n".join(lines).strip() + "\n", layer


def api_schema(url: str):
    page = fetch(url)
    if re.search(r"<pre[^>]*>", page):
        return extract_tl(page), extract_layer(page)
    return raw_tl(page)


def pinned_url(path: pathlib.Path):
    if not path.exists():
        return None
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            return line
    return None


def main() -> None:
    parser = argparse.ArgumentParser(description="download the tl schemas")
    parser.add_argument("out_dir", nargs="?", default="schema")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--url", help="raw tl file (or schema page) for api.tl instead of core.telegram.org")
    source.add_argument("--source-file", help="file whose first non-comment line is the pinned url; absent or empty means core.telegram.org")
    source.add_argument("--official-layer", action="store_true", help="print the layer published on core.telegram.org and exit")
    args = parser.parse_args()

    if args.official_layer:
        layer = extract_layer(fetch(OFFICIAL_API))
        if layer is None:
            raise SystemExit("layer number not found on the API schema page")
        print(layer)
        return

    url = args.url or (pinned_url(pathlib.Path(args.source_file)) if args.source_file else None) or OFFICIAL_API
    out_dir = pathlib.Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    tl, layer = api_schema(url)
    if layer is None:
        raise SystemExit(f"layer number not found in {url}")
    (out_dir / "api.tl").write_text(f"// Source: {url}\n// LAYER {layer}\n" + tl, encoding="utf-8")
    print(f"api.tl: layer {layer}, {len(tl.splitlines())} lines from {url}")

    mtproto = extract_tl(fetch(OFFICIAL_MTPROTO))
    (out_dir / "mtproto.tl").write_text(f"// Source: {OFFICIAL_MTPROTO}\n" + mtproto, encoding="utf-8")
    print(f"mtproto.tl: {len(mtproto.splitlines())} lines from {OFFICIAL_MTPROTO}")


if __name__ == "__main__":
    main()
