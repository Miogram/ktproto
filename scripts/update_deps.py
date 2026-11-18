#!/usr/bin/env python3
"""Finds newer versions for gradle/libs.versions.toml and the gradle wrapper.

    update_deps.py                      table of key, current, latest, source
    update_deps.py --apply              rewrite the changed versions in place
    update_deps.py --only a,b           just these keys (the wrapper is `gradle-wrapper`)
    update_deps.py --exclude a,b        all keys but these
    update_deps.py --pre                pre-releases for every key
    update_deps.py --catalog FILE       another catalog (a copy, to try --apply)
    update_deps.py --wrapper FILE       another gradle-wrapper.properties
    update_deps.py --self-test          version ordering and rewrite cases

Each [versions] key is looked up through the libraries (`module` or `group` + `name`) and
plugins (`id`, through its marker `<id>:<id>.gradle.plugin`) that use it, in the repositories
settings.gradle.kts declares, in order; the first repository that has a module answers for it.
A key used by several modules gets the newest version all of them have. Stable versions only,
unless the current one is a pre-release (then newer pre-releases are fine too) or --pre is given.
Keys whose modules come from an included build are skipped.
"""
import argparse
import json
import os
import re
import sys
import tomllib
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WRAPPER_KEY = "gradle-wrapper"
USER_AGENT = "miogram-update-deps"

REPOS = {
    "google": "https://dl.google.com/dl/android/maven2",
    "central": "https://repo.maven.apache.org/maven2",
    "portal": "https://plugins.gradle.org/m2",
}
GRADLE_CURRENT = "https://services.gradle.org/versions/current"
GRADLE_ALL = "https://services.gradle.org/versions/all"
GRADLE_DIST = "https://services.gradle.org/distributions"


# versions -----------------------------------------------------------------------------------

STABLE = 4
RANKS = {
    "dev": 0, "snapshot": 0, "nightly": 0,
    "alpha": 1, "a": 1, "eap": 1, "preview": 1, "pre": 1,
    "beta": 2, "b": 2, "m": 2, "milestone": 2,
    "rc": 3, "cr": 3,
}


def version_key(v):
    """sort key: release numbers, qualifier rank (dev < alpha < beta < rc < stable), the rest"""
    main = v.split("-", 1)[0]
    release = []
    for part in main.split("."):
        if not part.isdigit():
            break
        release.append(int(part))
    tokens = re.findall(r"\d+|[A-Za-z]+", v)
    rest = tokens[len(release):]
    rank = STABLE
    for t in rest:
        if t.isalpha() and t.lower() in RANKS:
            rank = RANKS[t.lower()]
            break
    tail = tuple(int(t) for t in rest if t.isdigit())
    return tuple(release + [0] * (6 - len(release))), rank, tail


def is_stable(v):
    return version_key(v)[1] == STABLE


def pick(current, candidate_sets, pre):
    """newest version present in every set the rules allow, or None when nothing beats current"""
    if not candidate_sets:
        return None
    common = set(candidate_sets[0])
    for s in candidate_sets[1:]:
        common &= set(s)
    cur = version_key(current)
    allow_pre = pre or not is_stable(current)
    ok = [v for v in common if (allow_pre or is_stable(v)) and version_key(v) > cur]
    return max(ok, key=version_key) if ok else None


# settings -----------------------------------------------------------------------------------

def block(text, name):
    """body of the first `name { ... }` block, or None"""
    m = re.search(r"\b" + re.escape(name) + r"\s*\{", text)
    if not m:
        return None
    depth, i = 1, m.end()
    while i < len(text) and depth:
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
        i += 1
    return text[m.end():i - 1]


REPO_RE = re.compile(
    r"\b(?P<google>google)\s*[({]"
    r"|\b(?P<central>mavenCentral)\s*[({]"
    r"|\b(?P<portal>gradlePluginPortal)\s*[({]"
    r"|\bmaven\s*\(\s*\"(?P<url1>[^\"]+)\""
    r"|\bmaven\s*\{[^}]*?(?:url\s*=\s*(?:uri\()?|setUrl\()\"(?P<url2>[^\"]+)\""
)


def repositories(section):
    if section is None:
        return None
    repos = block(section, "repositories")
    if repos is None:
        return None
    out = []
    for m in REPO_RE.finditer(repos):
        for name in ("google", "central", "portal"):
            if m.group(name):
                out.append((name, REPOS[name]))
        url = m.group("url1") or m.group("url2")
        if url:
            out.append((url, url.rstrip("/")))
    return out


def read(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except FileNotFoundError:
        return ""


def included_groups(root, settings):
    """maven groups served by includeBuild(...) and this build itself"""
    groups = set()
    dirs = [root] + [os.path.join(root, p) for p in re.findall(r"includeBuild\(\s*\"([^\"]+)\"", settings)]
    for i, d in enumerate(dirs):
        found = re.findall(r"(?m)^group\s*=\s*(\S+)", read(os.path.join(d, "gradle.properties")))
        found += re.findall(r"(?m)^\s*group\s*=\s*\"([^\"]+)\"", read(os.path.join(d, "build.gradle.kts")))
        groups.update(found)
        if i and not found:
            groups.add("*." + os.path.basename(os.path.normpath(d)))
    return groups


def from_included(group, groups):
    for g in groups:
        if g.startswith("*."):
            if group == g[2:] or group.endswith(g[1:]):
                return True
        elif group == g or group.startswith(g + "."):
            return True
    return False


# network ------------------------------------------------------------------------------------

class Fetcher:
    def __init__(self, timeout):
        self.timeout = timeout

    def get(self, url):
        """body, or None for a 404; raises OSError for anything else"""
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code in (403, 404):
                return None
            raise OSError(f"http {e.code}") from e

    def versions(self, base, group, artifact):
        body = self.get(f"{base}/{group.replace('.', '/')}/{artifact}/maven-metadata.xml")
        if body is None:
            return None
        return [e.text.strip() for e in ET.fromstring(body).iter("version") if e.text]


def describe(e):
    reason = getattr(e, "reason", None) or e
    return "timed out" if "timed out" in str(reason) else str(reason)


# catalog ------------------------------------------------------------------------------------

def modules_by_key(catalog):
    """key -> [(kind, group, artifact)] for libraries and plugin markers with version.ref"""
    out = {}
    for lib in catalog.get("libraries", {}).values():
        if not isinstance(lib, dict) or "version" not in lib or not isinstance(lib["version"], dict):
            continue
        ref = lib["version"].get("ref")
        if not ref:
            continue
        if "module" in lib:
            group, artifact = lib["module"].split(":", 1)
        else:
            group, artifact = lib["group"], lib["name"]
        out.setdefault(ref, []).append(("library", group, artifact))
    for plugin in catalog.get("plugins", {}).values():
        if isinstance(plugin, dict) and isinstance(plugin.get("version"), dict) and plugin["version"].get("ref"):
            pid = plugin["id"]
            out.setdefault(plugin["version"]["ref"], []).append(("plugin", pid, pid + ".gradle.plugin"))
    return out


def check_key(fetcher, key, current, modules, lib_repos, plugin_repos, groups, pre):
    if not isinstance(current, str):
        return current, None, "skipped: rich version"
    if not modules:
        return current, None, "skipped: no module uses it"
    if all(from_included(g, groups) for _, g, _ in modules):
        return current, None, "skipped: included build"
    sets, sources, errors, missing = [], [], [], []
    for kind, group, artifact in modules:
        if from_included(group, groups):
            continue
        found = None
        for name, base in plugin_repos if kind == "plugin" else lib_repos:
            try:
                found = fetcher.versions(base, group, artifact)
            except (OSError, ET.ParseError) as e:
                # a later repository may not be the one gradle would take
                errors.append(f"{name}: {describe(e)}")
                break
            if found is not None:
                sets.append(found)
                if name not in sources:
                    sources.append(name)
                break
        if found is None:
            missing.append(f"{group}:{artifact}")
    if missing and not sets:
        what = "error: " + errors[0] if errors else "skipped: not found " + ", ".join(missing)
        return current, None, what
    if missing:
        # a module that failed to answer must not get a version it may lack
        return current, None, "error: no answer for " + ", ".join(missing)
    return current, pick(current, sets, pre) or current, "+".join(sources)


def check_wrapper(fetcher, props, pre):
    m = re.search(r"distributionUrl=.*gradle-([^/-]+(?:-[a-z]+-\d+)?)-(bin|all)\.zip", props)
    if not m:
        return None, None, "skipped: no distributionUrl"
    current = m.group(1)
    try:
        if pre or not is_stable(current):
            data = json.loads(fetcher.get(GRADLE_ALL))
            found = [d["version"] for d in data
                     if not (d.get("snapshot") or d.get("nightly") or d.get("releaseNightly") or d.get("broken"))]
        else:
            found = [json.loads(fetcher.get(GRADLE_CURRENT))["version"]]
    except (OSError, ValueError, TypeError) as e:
        return current, None, "error: " + describe(e)
    return current, pick(current, [found], True) or current, "gradle"


# rewrite ------------------------------------------------------------------------------------

def rewrite_catalog(text, changes):
    """the catalog with only the given [versions] strings replaced"""
    out, section = [], None
    for line in text.splitlines(keepends=True):
        s = re.match(r"\s*\[([^\]]+)\]\s*(#.*)?$", line)
        if s:
            section = s.group(1).strip()
        elif section == "versions":
            m = re.match(r"(\s*)(\"?)([A-Za-z0-9_.-]+)\2(\s*=\s*)([\"'])([^\"']*)\5", line)
            if m and m.group(3) in changes and m.group(6) == changes[m.group(3)][0]:
                line = line[:m.start(6)] + changes[m.group(3)][1] + line[m.end(6):]
        out.append(line)
    return "".join(out)


def wrapper_sha(body):
    """the sha-256 in a downloaded `.sha256` file, or None for anything that is not 64 hex digits"""
    try:
        text = body.decode("ascii").strip().lower()
    except UnicodeDecodeError:
        return None
    return text if re.fullmatch(r"[0-9a-f]{64}", text) else None


def rewrite_wrapper(text, old, new, sha=None):
    if sha is not None and not re.fullmatch(r"[0-9a-f]{64}", sha):
        raise ValueError(f"not a sha-256: {sha!r}")
    text = re.sub(r"(distributionUrl=.*gradle-)" + re.escape(old) + r"(-(?:bin|all)\.zip)",
                  lambda m: m.group(1) + new + m.group(2), text)
    if sha:
        text = re.sub(r"(?m)^(distributionSha256Sum=).*$", lambda m: m.group(1) + sha, text)
    return text


# self test ----------------------------------------------------------------------------------

ORDER = [
    "1.0.0-dev-1", "1.0.0-alpha1", "1.0.0-alpha02", "1.0.0-alpha10", "1.0.0-beta1",
    "1.0.0-Beta2", "1.0.0-rc01", "1.0.0-RC2", "1.0.0", "1.0.1", "1.0.10", "1.1-alpha1", "1.1",
    "1.1.1", "2.1.0-1.0.29", "2.1.0-1.0.31", "2.1.10", "9.9.0-milestone-1", "9.9.0-rc-1",
    "9.9.0", "2026.09.00", "2026.10.00",
]
EQUAL = [("4.17", "4.17.0"), ("1.0", "1.0.0.0"), ("33.0.0-jre", "33.0.0-android")]
PICKS = [
    ("stable only", "1.4.0", [["1.4.0", "1.5.0-alpha01", "1.4.1"]], False, "1.4.1"),
    ("pre stays pre", "1.5.0-alpha29", [["1.4.0", "1.5.0-alpha29", "1.5.0-alpha30"]], False, "1.5.0-alpha30"),
    ("pre to stable", "1.5.0-alpha29", [["1.5.0-alpha30", "1.5.0-beta01", "1.5.0"]], False, "1.5.0"),
    ("pre to newer line", "1.5.0-rc01", [["1.5.0-rc01", "1.6.0-alpha01"]], False, "1.6.0-alpha01"),
    ("--pre", "1.4.0", [["1.4.0", "1.4.1", "1.5.0-beta01"]], True, "1.5.0-beta01"),
    ("common to all", "2.0", [["2.0", "2.1", "2.2"], ["2.0", "2.1"]], False, "2.1"),
    ("up to date", "2.2", [["2.0", "2.1", "2.2"]], False, None),
    ("never down", "3.0", [["2.0", "2.9"]], False, None),
]
CATALOG = (
    '[versions]\nagp = "9.4.1"   # keep\n"kotlin" = "2.4.20"\nother = "1.0"\n\n'
    '[libraries]\nx = { module = "a:b", version = "9.4.1" }\n'
)
CATALOG_WANT = (
    '[versions]\nagp = "9.5.0"   # keep\n"kotlin" = "2.4.21"\nother = "1.0"\n\n'
    '[libraries]\nx = { module = "a:b", version = "9.4.1" }\n'
)


def self_test():
    bad = []
    for a, b in zip(ORDER, ORDER[1:]):
        if not version_key(a) < version_key(b):
            bad.append(f"{a} < {b}")
    for a, b in EQUAL:
        if version_key(a) != version_key(b):
            bad.append(f"{a} == {b}")
    for name, current, sets, pre, want in PICKS:
        got = pick(current, sets, pre)
        if got != want:
            bad.append(f"{name}: want {want}, got {got}")
    got = rewrite_catalog(CATALOG, {"agp": ("9.4.1", "9.5.0"), "kotlin": ("2.4.20", "2.4.21")})
    if got != CATALOG_WANT:
        bad.append(f"catalog rewrite: {got!r}")
    props = "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.8.0-bin.zip\n"
    if rewrite_wrapper(props, "9.8.0", "9.9.0") != props.replace("9.8.0", "9.9.0"):
        bad.append("wrapper rewrite")
    sha = "ab" * 32
    shas = [(f"{sha}\n".encode(), sha), (sha.upper().encode(), sha), (b"ab" * 31, None), (f"{sha}0".encode(), None),
            (f"{sha}\ndistributionUrl=x".encode(), None), (f"{sha[:-1]}g".encode(), None), (b"<html>", None), (b"\xff" * 64, None)]
    for body, want in shas:
        if wrapper_sha(body) != want:
            bad.append(f"wrapper checksum {body!r}: want {want}")
    try:
        rewrite_wrapper("distributionSha256Sum=x\n", "9.8.0", "9.9.0", "x\ndistributionUrl=https\\://evil")
        bad.append("wrapper rewrite took a bad checksum")
    except ValueError:
        pass
    total = len(ORDER) - 1 + len(EQUAL) + len(PICKS) + 2 + len(shas) + 1
    for b in bad:
        print(f"self test: {b}", file=sys.stderr)
    if bad:
        sys.exit(f"self test: {len(bad)} of {total} failed")
    print(f"  self test: {total} cases pass")


# main ---------------------------------------------------------------------------------------

def keys_filter(value):
    return {k.strip() for k in value.split(",") if k.strip()} if value else None


def table(rows):
    head = ("key", "current", "latest", "source")
    widths = [max(len(str(r[i])) for r in rows + [head]) for i in range(3)]
    print("  ".join(h.ljust(w) for h, w in zip(head, widths)) + "  " + head[3])
    for r in rows:
        print("  ".join(str(c).ljust(w) for c, w in zip(r, widths)) + "  " + r[3])


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--pre", action="store_true")
    ap.add_argument("--only")
    ap.add_argument("--exclude")
    ap.add_argument("--catalog", default=os.path.join(ROOT, "gradle", "libs.versions.toml"))
    ap.add_argument("--wrapper", default=os.path.join(ROOT, "gradle", "wrapper", "gradle-wrapper.properties"))
    ap.add_argument("--timeout", type=float, default=15)
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args(argv)
    if args.self_test:
        self_test()
        return

    text = read(args.catalog)
    if not text:
        sys.exit(f"no catalog at {args.catalog}")
    catalog = tomllib.loads(text)
    settings = read(os.path.join(ROOT, "settings.gradle.kts"))
    lib_repos = repositories(block(settings, "dependencyResolutionManagement")) \
        or [("google", REPOS["google"]), ("central", REPOS["central"])]
    plugin_repos = repositories(block(settings, "pluginManagement")) or [("portal", REPOS["portal"])]
    groups = included_groups(ROOT, settings)
    modules = modules_by_key(catalog)
    versions = catalog.get("versions", {})

    only, exclude = keys_filter(args.only), keys_filter(args.exclude) or set()
    known = set(versions) | {WRAPPER_KEY}
    for k in sorted((only or set()) | exclude):
        if k not in known:
            print(f"unknown key {k}", file=sys.stderr)
    keys = [k for k in versions if (only is None or k in only) and k not in exclude]
    want_wrapper = (only is None or WRAPPER_KEY in only) and WRAPPER_KEY not in exclude

    fetcher = Fetcher(args.timeout)
    props = read(args.wrapper)
    with ThreadPoolExecutor(max_workers=8) as pool:
        jobs = {k: pool.submit(check_key, fetcher, k, versions[k], modules.get(k, []),
                               lib_repos, plugin_repos, groups, args.pre) for k in keys}
        wrapper_job = pool.submit(check_wrapper, fetcher, props, args.pre) if want_wrapper and props else None
        results = {k: j.result() for k, j in jobs.items()}
        wrapper = wrapper_job.result() if wrapper_job else None

    rows, changes = [], {}
    for k in keys:
        current, latest, source = results[k]
        rows.append((k, current, latest or "-", source))
        if latest and latest != current:
            changes[k] = (current, latest)
    if wrapper:
        current, latest, source = wrapper
        rows.append((WRAPPER_KEY, current or "-", latest or "-", source))
    table(rows)
    wrapper_change = wrapper and wrapper[1] and wrapper[1] != wrapper[0]
    newer = [f"{k} {a} -> {b}" for k, (a, b) in changes.items()]
    if wrapper_change:
        newer.append(f"{WRAPPER_KEY} {wrapper[0]} -> {wrapper[1]}")
    print(f"\n{len(newer)} of {len(rows)} newer" + (": " + ", ".join(newer) if newer else ""))

    if not args.apply:
        return
    if changes:
        updated = rewrite_catalog(text, changes)
        with open(args.catalog, "w", encoding="utf-8") as f:
            f.write(updated)
        print(f"updated {args.catalog}")
    if wrapper_change:
        sha = None
        if re.search(r"(?m)^distributionSha256Sum=", props):
            kind = re.search(r"gradle-[^/]+-(bin|all)\.zip", props).group(1)
            try:
                body = fetcher.get(f"{GRADLE_DIST}/gradle-{wrapper[1]}-{kind}.zip.sha256")
            except OSError as e:
                body, reason = None, describe(e)
            else:
                reason = "not found"
            if body is None:
                print(f"wrapper left alone: checksum {reason}", file=sys.stderr)
                return
            sha = wrapper_sha(body)
            if sha is None:
                print("wrapper left alone: the checksum download is not a sha-256", file=sys.stderr)
                return
        with open(args.wrapper, "w", encoding="utf-8") as f:
            f.write(rewrite_wrapper(props, wrapper[0], wrapper[1], sha))
        print(f"updated {args.wrapper}")


if __name__ == "__main__":
    main(sys.argv[1:])
