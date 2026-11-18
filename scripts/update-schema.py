#!/usr/bin/env python3
"""downloads the tl schemas into schema/

the api schema comes from core.telegram.org unless a pinned url is given, for a layer telegram
has not published there yet. the mtproto and end-to-end schemas always come from
core.telegram.org. the first lines of api.tl and secret.tl record the source url and the layer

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
OFFICIAL_SECRET = "https://core.telegram.org/schema/end-to-end"
SECRET_ROOT = "DecryptedMessageLayer"


# what a tl line may hold besides a comment: the generator copies the text into kotlin source, so
# anything that could end a comment or a string (`*/`, quotes, backticks, `$`) stops the update
CODE_LINE = re.compile(r"[A-Za-z0-9_.#:?<>{}!%*\[\] =;-]+")


def check_lines(text: str, source: str) -> str:
    for number, line in enumerate(text.splitlines(), 1):
        code = line.split("//", 1)[0].strip()
        if code and not CODE_LINE.fullmatch(code):
            raise SystemExit(f"{source}: line {number} is outside the tl grammar: {line!r}")
    return text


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


def secret_schema(text: str):
    """the end-to-end page lists constructors under the layer that added or changed them (`===N===`).

    one flat file comes out: the newest form of a constructor keeps its name, older forms get the
    layer they come from appended (`decryptedMessage8`, as tdlib names them), and only constructors
    reachable from decryptedMessageLayer stay (the page also carries group call types). the layer is
    the newest one that changed a kept constructor
    """
    entries = []
    layer = 0
    for line in text.splitlines():
        line = line.strip()
        section = re.fullmatch(r"===(\d+)===", line)
        if section:
            layer = int(section.group(1))
            continue
        if not line or line.startswith("//"):
            continue
        match = re.fullmatch(r"([A-Za-z_][\w.]*)#([0-9a-f]+)((?:\s+[^=]+?)?)\s*=\s*([\w.]+)\s*;", line)
        if not match:
            raise SystemExit(f"unexpected line in the end-to-end schema: {line}")
        name, ident, params, result = match.groups()
        entries.append((layer, name, ident, params.strip(), result))
    newest = {name: index for index, (_, name, _, _, _) in enumerate(entries)}
    reachable = {SECRET_ROOT}
    while True:
        found = set(reachable)
        for _, _, _, params, result in entries:
            if result in reachable:
                found.update(re.findall(r"\b([A-Z]\w*)", params))
        if found == reachable:
            break
        reachable = found
    kept = [(index, entry) for index, entry in enumerate(entries) if entry[4] in reachable]
    lines = ["---types---", "", "true#3fedd339 = True;", ""]
    for index, (layer, name, ident, params, result) in kept:
        renamed = name if newest[name] == index else f"{name}{layer}"
        lines.append(" ".join(part for part in (f"{renamed}#{ident}", params, f"= {result};") if part))
    return "\n".join(lines) + "\n", max(entry[0] for _, entry in kept)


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
    check_lines(tl, url)
    if layer is None:
        raise SystemExit(f"layer number not found in {url}")
    (out_dir / "api.tl").write_text(f"// Source: {url}\n// LAYER {layer}\n" + tl, encoding="utf-8")
    print(f"api.tl: layer {layer}, {len(tl.splitlines())} lines from {url}")

    mtproto = check_lines(extract_tl(fetch(OFFICIAL_MTPROTO)), OFFICIAL_MTPROTO)
    (out_dir / "mtproto.tl").write_text(f"// Source: {OFFICIAL_MTPROTO}\n" + mtproto, encoding="utf-8")
    print(f"mtproto.tl: {len(mtproto.splitlines())} lines from {OFFICIAL_MTPROTO}")

    secret, secret_layer = secret_schema(extract_tl(fetch(OFFICIAL_SECRET)))
    check_lines(secret, OFFICIAL_SECRET)
    (out_dir / "secret.tl").write_text(f"// Source: {OFFICIAL_SECRET}\n// LAYER {secret_layer}\n" + secret, encoding="utf-8")
    print(f"secret.tl: layer {secret_layer}, {len(secret.splitlines())} lines from {OFFICIAL_SECRET}")


if __name__ == "__main__":
    main()
