#!/usr/bin/env python3
"""Helpers for publish-mirror.sh and the stripped sources jars: prune, strip comments, secret scan.

    mirror_tool.py prune TREE EXCLUDE_FILE
    mirror_tool.py strip TREE
    mirror_tool.py selftest
    mirror_tool.py scan TREE --values FILE...
    mirror_tool.py fill TEMPLATE OUT KEY=VALUE...

The comment stripper is a small lexer per language, so `//` in strings, raw strings, string
templates, char literals, regex literals and backtick names are never taken for comments.
VitePress region markers (`// #region name`, `// #endregion name` alone on their line) stay.
"""
import fnmatch
import io
import json
import os
import re
import shutil
import sys
import zipfile

SENT = "\x00"
NOGLUE = "\x01"
LICENSE_RE = re.compile(r"copyright|licen[cs]e|spdx-license", re.I)
REGION_RE = re.compile(r"//[ \t]*#(?:region|endregion)\b[^\n]*")
REGION_LANGS = ("kotlin", "java", "js")


class LexError(Exception):
    pass


KOTLIN_SPECIAL = re.compile(r"[/\"'`{}]")
KOTLIN_STRING_SPECIAL = re.compile(r"[\\\"\n$]")
KOTLIN_RAW_SPECIAL = re.compile(r"[\"$]")
JS_WORD = re.compile(r"[A-Za-z_$][\w$]*|\d[\w.]*")
JS_REGEX_KEYWORDS = {
    "return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw", "case", "do",
    "else", "yield", "await",
}


class Lexer:
    """Splits a source into ('code' | 'str' | 'comment' | 'decl', text) segments."""

    def __init__(self, s):
        self.s = s
        self.n = len(s)
        self.i = 0
        self.out = []

    def push(self, kind, text):
        if not text:
            return
        if kind != "comment" and self.out and self.out[-1][0] == kind:
            self.out[-1][1] += text
        else:
            self.out.append([kind, text])

    def emit(self, kind, a, b):
        if b > a:
            self.push(kind, self.s[a:b])

    def line_end(self, i):
        j = self.s.find("\n", i)
        return self.n if j < 0 else j

    def block_end(self, i, nested):
        s = self.s
        if not nested:
            j = s.find("*/", i + 2)
            if j < 0:
                raise LexError(f"unterminated block comment at {i}")
            return j + 2
        depth = 0
        while i < self.n:
            if s.startswith("/*", i):
                depth += 1
                i += 2
            elif s.startswith("*/", i):
                depth -= 1
                i += 2
                if depth == 0:
                    return i
            else:
                i += 1
        raise LexError("unterminated block comment")

    def quoted(self, i, quote, escapes=True, multiline=False):
        """end of a simple quoted literal starting at i (the opening quote)"""
        s = self.s
        j = i + len(quote)
        while j < self.n:
            if escapes and s[j] == "\\":
                j += 2
                continue
            if s.startswith(quote, j):
                return j + len(quote)
            if s[j] == "\n" and not multiline:
                raise LexError(f"unterminated literal at {i}: {s[i:j]!r}")
            j += 1
        raise LexError(f"unterminated literal at {i}")

    def template(self, start, inner):
        """at `${`: emits the string up to it, the expression, the closing brace; returns the new start"""
        self.emit("str", start, self.i)
        self.emit("code", self.i, self.i + 2)
        self.i += 2
        inner(in_template=True)
        self.emit("code", self.i, self.i + 1)
        self.i += 1
        return self.i

    # kotlin -----------------------------------------------------------------------------------

    def kotlin(self, in_template=False):
        s = self.s
        start = self.i
        depth = 0
        while self.i < self.n:
            m = KOTLIN_SPECIAL.search(s, self.i)
            if not m:
                self.i = self.n
                break
            i = self.i = m.start()
            c = s[i]
            if c == "/" and s.startswith("//", i):
                self.emit("code", start, i)
                j = self.line_end(i)
                self.emit("comment", i, j)
                self.i = start = j
                continue
            if c == "/" and s.startswith("/*", i):
                self.emit("code", start, i)
                j = self.block_end(i, nested=True)
                self.emit("comment", i, j)
                self.i = start = j
                continue
            if c == '"':
                self.emit("code", start, i)
                if s.startswith('"""', i):
                    self.kotlin_raw()
                else:
                    self.kotlin_string()
                start = self.i
                continue
            if c == "'":
                self.emit("code", start, i)
                j = self.quoted(i, "'")
                self.emit("str", i, j)
                self.i = start = j
                continue
            if c == "`":
                j = s.find("`", i + 1)
                if j < 0 or "\n" in s[i:j]:
                    raise LexError(f"unterminated backtick name at {i}")
                self.i = j + 1
                continue
            if c == "{":
                depth += 1
            elif c == "}":
                if in_template and depth == 0:
                    self.emit("code", start, i)
                    return
                depth -= 1
            self.i += 1
        if in_template:
            raise LexError("unterminated string template")
        self.emit("code", start, self.n)

    def kotlin_string(self):
        s = self.s
        start = self.i
        self.i += 1
        while self.i < self.n:
            m = KOTLIN_STRING_SPECIAL.search(s, self.i)
            if not m:
                break
            self.i = m.start()
            c = s[self.i]
            if c == "\\":
                self.i += 2
            elif c == '"':
                self.i += 1
                self.emit("str", start, self.i)
                return
            elif c == "\n":
                raise LexError(f"unterminated string at {start}")
            elif s.startswith("${", self.i):
                start = self.template(start, self.kotlin)
            else:
                self.i += 1
        raise LexError(f"unterminated string at {start}")

    def kotlin_raw(self):
        s = self.s
        start = self.i
        self.i += 3
        while self.i < self.n:
            m = KOTLIN_RAW_SPECIAL.search(s, self.i)
            if not m:
                break
            self.i = m.start()
            if s.startswith('"""', self.i):
                while self.i < self.n and s[self.i] == '"':
                    self.i += 1
                self.emit("str", start, self.i)
                return
            if s.startswith("${", self.i):
                start = self.template(start, self.kotlin)
            else:
                self.i += 1
        raise LexError(f"unterminated raw string at {start}")

    # javascript and typescript ----------------------------------------------------------------

    def js(self, in_template=False):
        s = self.s
        start = self.i
        depth = 0
        last = ""
        while self.i < self.n:
            i = self.i
            c = s[i]
            if c in " \t\n":
                self.i += 1
                continue
            if s.startswith("//", i):
                self.emit("code", start, i)
                j = self.line_end(i)
                self.emit("comment", i, j)
                self.i = start = j
                continue
            if s.startswith("/*", i):
                self.emit("code", start, i)
                j = self.block_end(i, nested=False)
                self.emit("comment", i, j)
                self.i = start = j
                continue
            if c == "/" and (last == "" or last in JS_REGEX_KEYWORDS or (not JS_WORD.match(last) and last not in ")]")):
                self.emit("code", start, i)
                j = self.js_regex(i)
                self.emit("str", i, j)
                self.i = start = j
                last = "a"
                continue
            if c in "\"'":
                self.emit("code", start, i)
                j = self.quoted(i, c)
                self.emit("str", i, j)
                self.i = start = j
                last = "a"
                continue
            if c == "`":
                self.emit("code", start, i)
                self.js_template()
                start = self.i
                last = "a"
                continue
            m = JS_WORD.match(s, i)
            if m:
                last = m.group()
                self.i = m.end()
                continue
            if c == "{":
                depth += 1
            elif c == "}":
                if in_template and depth == 0:
                    self.emit("code", start, i)
                    return
                depth -= 1
            last = c
            self.i += 1
        if in_template:
            raise LexError("unterminated template literal")
        self.emit("code", start, self.n)

    def js_regex(self, i):
        """end of the regex literal starting at i, flags included"""
        s = self.s
        j = i + 1
        in_class = False
        while j < self.n:
            c = s[j]
            if c == "\\":
                j += 2
                continue
            if c == "\n":
                raise LexError(f"unterminated regex literal at {i}")
            if in_class:
                in_class = c != "]"
            elif c == "[":
                in_class = True
            elif c == "/":
                j += 1
                while j < self.n and (s[j].isalnum() or s[j] == "_"):
                    j += 1
                return j
            j += 1
        raise LexError(f"unterminated regex literal at {i}")

    def js_template(self):
        s = self.s
        start = self.i
        self.i += 1
        while self.i < self.n:
            c = s[self.i]
            if c == "\\":
                self.i += 2
            elif c == "`":
                self.i += 1
                self.emit("str", start, self.i)
                return
            elif s.startswith("${", self.i):
                start = self.template(start, self.js)
            else:
                self.i += 1
        raise LexError(f"unterminated template literal at {start}")

    # css --------------------------------------------------------------------------------------

    def css(self):
        s = self.s
        start = self.i
        while self.i < self.n:
            i = self.i
            c = s[i]
            if s.startswith("/*", i):
                self.emit("code", start, i)
                j = self.block_end(i, nested=False)
                self.emit("comment", i, j)
                self.i = start = j
            elif c in "\"'":
                self.emit("code", start, i)
                j = self.quoted(i, c)
                self.emit("str", i, j)
                self.i = start = j
            else:
                self.i += 1
        self.emit("code", start, self.n)

    # java and c -------------------------------------------------------------------------------

    def clike(self, java):
        s = self.s
        start = 0
        while self.i < self.n:
            i = self.i
            c = s[i]
            if s.startswith("//", i):
                self.emit("code", start, i)
                j = self.line_end(i)
                while not java and j < self.n and s[j - 1] == "\\":
                    j = self.line_end(j + 1)
                self.emit("comment", i, j)
                self.i = start = j
            elif s.startswith("/*", i):
                self.emit("code", start, i)
                j = self.block_end(i, nested=False)
                self.emit("comment", i, j)
                self.i = start = j
            elif c == '"' or c == "'":
                self.emit("code", start, i)
                if java and s.startswith('"""', i):
                    j = self.quoted(i, '"""', multiline=True)
                elif not java and c == '"' and re.search(r"(?<![A-Za-z0-9_])(?:u8|[uUL])?R$", s[max(0, i - 3):i]):
                    m = re.match(r'"([^()\\ \n]{0,16})\(', s[i:])
                    if not m:
                        raise LexError(f"bad raw string at {i}")
                    k = s.find(")" + m.group(1) + '"', i + m.end())
                    if k < 0:
                        raise LexError(f"unterminated raw string at {i}")
                    j = k + len(m.group(1)) + 2
                else:
                    j = self.quoted(i, c)
                self.emit("str", i, j)
                self.i = start = j
            else:
                self.i += 1
        self.emit("code", start, self.n)

    # xml and vue ------------------------------------------------------------------------------

    def xml(self, vue=False):
        s = self.s
        start = 0
        while self.i < self.n:
            i = self.i
            block = re.match(r"<(script|style)\b", s[i:i + 7], re.I) if vue else None
            if s.startswith("<!--", i):
                self.emit("code", start, i)
                j = s.find("-->", i + 4)
                if j < 0:
                    raise LexError(f"unterminated xml comment at {i}")
                self.emit("comment", i, j + 3)
                self.i = start = j + 3
            elif s.startswith("<![CDATA[", i):
                self.emit("code", start, i)
                j = s.find("]]>", i)
                if j < 0:
                    raise LexError(f"unterminated cdata at {i}")
                self.emit("str", i, j + 3)
                self.i = start = j + 3
            elif s.startswith("<?", i):
                self.emit("code", start, i)
                j = s.find("?>", i)
                if j < 0:
                    raise LexError(f"unterminated processing instruction at {i}")
                self.emit("decl", i, j + 2)
                self.i = start = j + 2
            elif block:
                body = self.tag_end(i)
                close = s.lower().find("</" + block.group(1).lower(), body)
                if close < 0:
                    raise LexError(f"unterminated <{block.group(1)}> at {i}")
                self.emit("code", start, body)
                sub = Lexer(s[body:close])
                if block.group(1).lower() == "script":
                    sub.js()
                else:
                    sub.css()
                for kind, text in sub.out:
                    self.push(kind, text)
                self.i = start = close
            elif s[i] == "<":
                self.i = self.tag_end(i)
            else:
                self.i += 1
        self.emit("code", start, self.n)

    def tag_end(self, i):
        """the index after the `>` of the tag starting at i, quoted attributes skipped"""
        s = self.s
        j = i + 1
        while j < self.n and s[j] != ">":
            if s[j] in "\"'":
                k = s.find(s[j], j + 1)
                if k < 0:
                    raise LexError(f"unterminated attribute at {j}")
                j = k
            j += 1
        return j + 1

    # hash comments ----------------------------------------------------------------------------

    def hash(self, quotes="", markers="#", line_start_only=False, triple=False, cmake=False):
        s = self.s
        start = 0
        at_line_start = True
        while self.i < self.n:
            i = self.i
            c = s[i]
            if c == "\n":
                at_line_start = True
                self.i += 1
                continue
            if c in " \t":
                self.i += 1
                continue
            if line_start_only:
                if at_line_start and c in markers and not continued(s, i):
                    self.emit("code", start, i)
                    j = self.line_end(i)
                    self.emit("comment", i, j)
                    self.i = start = j
                else:
                    self.i = self.line_end(i)
                at_line_start = False
                continue
            at_line_start = False
            if c == "#":
                self.emit("code", start, i)
                m = re.match(r"#\[(=*)\[", s[i:]) if cmake else None
                if m:
                    k = s.find("]" + m.group(1) + "]", i + m.end())
                    if k < 0:
                        raise LexError(f"unterminated bracket comment at {i}")
                    j = k + len(m.group(1)) + 2
                else:
                    j = self.line_end(i)
                self.emit("comment", i, j)
                self.i = start = j
            elif c in quotes:
                if triple and s.startswith(c * 3, i):
                    j = self.quoted(i, c * 3, escapes=c == '"', multiline=True)
                else:
                    j = self.quoted(i, c, escapes=c == '"', multiline=cmake)
                self.emit("code", start, i)
                self.emit("str", i, j)
                self.i = start = j
            elif cmake and c == "[" and re.match(r"\[(=*)\[", s[i:]):
                m = re.match(r"\[(=*)\[", s[i:])
                k = s.find("]" + m.group(1) + "]", i + m.end())
                if k < 0:
                    raise LexError(f"unterminated bracket argument at {i}")
                j = k + len(m.group(1)) + 2
                self.emit("code", start, i)
                self.emit("str", i, j)
                self.i = start = j
            else:
                self.i += 1
        self.emit("code", start, self.n)


def continued(s, i):
    """a .properties line continues the previous one when that ends in an odd run of backslashes"""
    k = s.rfind("\n", 0, i)
    if k <= 0:
        return False
    b = 0
    while k - 1 - b >= 0 and s[k - 1 - b] == "\\":
        b += 1
    return b % 2 == 1


def language(path):
    name = os.path.basename(path)
    ext = os.path.splitext(name)[1].lower()
    if ext in (".kt", ".kts"):
        return "kotlin"
    if ext == ".java":
        return "java"
    if ext in (".js", ".mjs", ".cjs", ".ts", ".mts", ".cts"):
        return "js"
    if ext == ".css":
        return "css"
    if ext == ".vue":
        return "vue"
    if ext in (".c", ".h", ".cc", ".cpp", ".hpp", ".cxx", ".hh"):
        return "c"
    if ext == ".xml":
        return "xml"
    if ext == ".pro":
        return "pro"
    if ext == ".toml":
        return "toml"
    if ext == ".cmake" or name == "CMakeLists.txt":
        return "cmake"
    if ext == ".properties":
        return "properties"
    if name == ".gitignore":
        return "gitignore"
    return None


def lex(text, lang):
    lx = Lexer(text)
    if lang == "kotlin":
        lx.kotlin()
    elif lang == "java":
        lx.clike(java=True)
    elif lang == "js":
        lx.js()
    elif lang == "css":
        lx.css()
    elif lang == "vue":
        lx.xml(vue=True)
    elif lang == "c":
        lx.clike(java=False)
    elif lang == "xml":
        lx.xml()
    elif lang == "pro":
        lx.hash(quotes="\"'")
    elif lang == "toml":
        lx.hash(quotes="\"'", triple=True)
    elif lang == "cmake":
        lx.hash(quotes='"', cmake=True)
    elif lang == "properties":
        lx.hash(markers="#!", line_start_only=True)
    elif lang == "gitignore":
        lx.hash(markers="#", line_start_only=True)
    else:
        raise ValueError(lang)
    return lx.out


WORD = re.compile(r"[\w$@]")
OPS = set("+-*/%<>=!&|^~?:.")


def join_at(left, right, glue=True):
    """the text around a removed comment on one line"""
    lw = left.rstrip(" \t")
    rw = right.lstrip(" \t")
    if lw.strip() == "":
        return left + rw
    if rw == "":
        return lw
    spaced = lw != left or rw != right
    a, b = lw[-1], rw[0]
    need = spaced or (glue and ((WORD.match(a) and WORD.match(b)) or (a in OPS and b in OPS)))
    return lw + (" " if need else "") + rw


def strip_text(text, lang):
    """returns (new text, removed comments, kept license headers); text unchanged without comments"""
    segs = lex(text, lang)
    if "".join(t for _, t in segs) != text:
        raise LexError("lexer lost text")
    if not any(k == "comment" for k, _ in segs):
        return text, 0, 0
    header = []
    for idx, (kind, t) in enumerate(segs):
        if kind == "comment":
            header.append(idx)
        elif kind == "decl" or t.strip() == "":
            continue
        else:
            break
    keep = set(header) if any(LICENSE_RE.search(segs[k][1]) for k in header) else set()
    pieces = []
    protected = set()
    offset = 0
    removed = 0
    tail = ""
    for idx, (kind, t) in enumerate(segs):
        after = segs[idx + 1][1] if idx + 1 < len(segs) else ""
        marker = (
            kind == "comment" and lang in REGION_LANGS and REGION_RE.fullmatch(t)
            and tail.strip() == "" and (after == "" or after.startswith("\n"))
        )
        if kind == "comment" and idx not in keep and not marker:
            removed += 1
            html = t.startswith("<!--")
            sent = NOGLUE if html else SENT
            if "\n" in t and not html:
                code_before = tail.strip() != ""
                code_after = after.split("\n", 1)[0].strip() != ""
                t = sent + "\n" + sent if code_before and code_after else sent
            else:
                t = sent
        elif kind == "str":
            for m in re.finditer("\n", t):
                protected.add(offset + m.start())
        pieces.append(t)
        offset += len(t)
        tail = t.rsplit("\n", 1)[1] if "\n" in t else tail + t
    joined = "".join(pieces)
    lines = []
    pos = 0
    prot = False
    for line in joined.split("\n"):
        lines.append((line, prot))
        end = pos + len(line)
        prot = end in protected
        pos = end + 1
    trailing_newline = text.endswith("\n")
    if trailing_newline and lines and lines[-1][0] == "":
        lines.pop()
    out = []  # (line, blank_unprotected)
    for line, prot in lines:
        if SENT in line or NOGLUE in line:
            parts = re.split("([\x00\x01])", line)
            acc = parts[0]
            for sep, p in zip(parts[1::2], parts[2::2]):
                acc = join_at(acc, p, glue=sep == SENT)
            if acc.strip() == "":
                continue
            line = acc
        blank = not prot and line.strip() == ""
        if blank and (not out or out[-1][1]):
            continue
        out.append((line, blank))
    while out and out[-1][1]:
        out.pop()
    result = "\n".join(line for line, _ in out) + ("\n" if trailing_newline else "")
    if SENT in result or NOGLUE in result:
        raise LexError("sentinel left in output")
    return result, removed, len(keep)


def code_tokens(text, lang):
    """the non-comment content for the before/after check: strings exact, code without whitespace"""
    toks = []
    for kind, t in lex(text, lang):
        if kind == "comment":
            continue
        if kind == "str":
            toks.append(["s", t])
        else:
            code = re.sub(r"\s+", "", t)
            if toks and toks[-1][0] == "c":
                toks[-1][1] += code
            elif code:
                toks.append(["c", code])
    return toks


def cmd_strip(tree):
    stats = {}
    kept = []
    for root, dirs, files in os.walk(tree):
        dirs[:] = sorted(d for d in dirs if d != ".git")
        for f in sorted(files):
            path = os.path.join(root, f)
            lang = language(path)
            if not lang:
                continue
            rel = os.path.relpath(path, tree)
            with open(path, "rb") as fh:
                raw = fh.read()
            try:
                text = raw.decode("utf-8")
            except UnicodeDecodeError:
                sys.exit(f"strip: {rel} is not utf-8")
            if SENT in text or NOGLUE in text or "\r" in text:
                sys.exit(f"strip: {rel} has NUL, \\x01 or CR characters, not handled")
            try:
                new, removed, headers = strip_text(text, lang)
            except LexError as e:
                sys.exit(f"strip: {rel}: {e}")
            if headers:
                kept.append(rel)
            if new == text:
                continue
            a = code_tokens(text, lang)
            b = code_tokens(new, lang)
            if a != b:
                sys.exit(f"strip: {rel}: code changed by the stripper, refusing")
            with open(path, "w", encoding="utf-8", newline="") as fh:
                fh.write(new)
            st = stats.setdefault(lang, [0, 0, 0])
            st[0] += 1
            st[1] += removed
            st[2] += len(raw) - len(new.encode("utf-8"))
    for lang, (files, comments, saved) in sorted(stats.items()):
        print(f"  {lang}: {comments} comments removed from {files} files ({saved} bytes)")
    for rel in kept:
        print(f"  license header kept: {rel}")


# prune --------------------------------------------------------------------------------------


def read_patterns(path):
    pats = []
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if line and not line.startswith("#"):
                pats.append(line)
    return pats


def matches(rel, is_dir, pats):
    name = rel.rsplit("/", 1)[-1]
    for p in pats:
        dir_only = p.endswith("/")
        q = p.rstrip("/")
        if dir_only and not is_dir:
            continue
        if q.startswith("/") or "/" in q:
            if fnmatch.fnmatchcase(rel, q.lstrip("/")):
                return True
        elif fnmatch.fnmatchcase(name, q):
            return True
    return False


def cmd_prune(tree, exclude):
    pats = read_patterns(exclude)
    for root, dirs, files in os.walk(tree, topdown=True):
        rel_root = os.path.relpath(root, tree)
        rel_root = "" if rel_root == "." else rel_root + "/"
        for d in sorted(dirs):
            if matches(rel_root + d, True, pats):
                shutil.rmtree(os.path.join(root, d))
                print(f"  removed {rel_root}{d}/")
        dirs[:] = [d for d in dirs if os.path.isdir(os.path.join(root, d))]
        for f in sorted(files):
            if matches(rel_root + f, False, pats):
                os.remove(os.path.join(root, f))
                print(f"  removed {rel_root}{f}")


# fill ---------------------------------------------------------------------------------------


def cmd_fill(template, out, pairs):
    text = open(template, encoding="utf-8").read()
    for pair in pairs:
        key, sep, value = pair.partition("=")
        if not sep or f"@{key}@" not in text:
            sys.exit(f"fill: @{key}@ is not in {template}")
        text = text.replace(f"@{key}@", value)
    left = re.search(r"@[A-Z_]+@", text)
    if left:
        sys.exit(f"fill: {left.group()} of {template} has no value")
    with open(out, "w", encoding="utf-8") as fh:
        fh.write(text)


# secret scan --------------------------------------------------------------------------------

PATTERNS = [
    ("google api key", rb"AIza[0-9A-Za-z_\-]{35}"),
    ("telegram bot token", rb"(?<![0-9])[0-9]{6,12}:AA[0-9A-Za-z_\-]{33}(?![0-9A-Za-z_\-])"),
    ("github token", rb"(?<![0-9A-Za-z_])gh[pousr]_[0-9A-Za-z]{36}(?![0-9A-Za-z_])"),
    ("private key", rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----"),
    ("signing password", rb"(?i)(?:store|key)Password\s*=\s*\"[^\"$\s]{4,}\""),
    ("signing password", rb"(?im)^\s*[\w.]*(?:store|key)Password\s*[=:]\s*[^\s\"(]{4,}\s*$"),
    ("lan address", rb"(?<![0-9.])(?:10\.[0-9]{1,3}|192\.168|172\.(?:1[6-9]|2[0-9]|3[01]))\.[0-9]{1,3}\.[0-9]{1,3}(?![0-9.])"),
    ("internal reference", rb"(?i)\bjournal\s+[0-9]{3,4}\b"),
    ("internal reference", rb"\bAGENTS\.md\b"),
    ("internal reference", rb"\bdocs/(?:PLAN|PROGRESS|NOTES|TESTING|ARCHITECTURE|PROTOCOL|decisions/|journal/|[0-9]{2}-[0-9]{2}-sec)"),
]
FORBIDDEN_NAMES = re.compile(r"(?i)^(local\.properties|google-services\.json|.*\.(jks|keystore|p12|pfx|pem|key|gpg|asc))$")
SECRET_KEY = re.compile(r"(?i)(api|hash|key|secret|token|password|passwd|appid|app_id|sender|project)")
SECRET_ENV = re.compile(r"(?i)(token|password|passwd|secret)|^(ORG_GRADLE_PROJECT_|TELEGRAM_)")


def secret_value(value):
    return len(value) >= 5 and value.lower() not in ("true", "false")


def secret_values(files):
    vals = {}
    for f in files:
        if not os.path.isfile(f):
            continue
        for line in open(f, encoding="utf-8", errors="replace"):
            m = re.match(r"\s*([^#!=:\s]+)\s*[=:]\s*(.*?)\s*$", line)
            if m and SECRET_KEY.search(m.group(1)) and secret_value(m.group(2)):
                vals[m.group(2)] = f"{os.path.basename(f)}:{m.group(1)}"
    for env, value in os.environ.items():
        if SECRET_ENV.search(env) and SECRET_KEY.search(env) and secret_value(value):
            vals[value] = f"${env}"
    return vals


def scan_bytes(data, where, regexes, hits):
    for label, rx in regexes:
        m = rx.search(data)
        if m:
            hits.append(f"{where}: {label}")
    if data[:4] == b"PK\x03\x04":
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for info in z.infolist():
                    if not info.is_dir():
                        scan_bytes(z.read(info), f"{where}!{info.filename}", regexes, hits)
        except zipfile.BadZipFile:
            pass


def cmd_scan(tree, value_files):
    regexes = [(label, re.compile(p)) for label, p in PATTERNS]
    for value, source in secret_values(value_files).items():
        v = re.escape(value.encode("utf-8"))
        rx = rb"(?<![0-9])" + v + rb"(?![0-9])" if value.isdigit() else v
        regexes.append((f"value of {source}", re.compile(rx)))
    hits = []
    count = 0
    for root, dirs, files in os.walk(tree):
        dirs[:] = [d for d in dirs if d != ".git"]
        for f in files:
            path = os.path.join(root, f)
            rel = os.path.relpath(path, tree)
            count += 1
            if FORBIDDEN_NAMES.match(f):
                hits.append(f"{rel}: file not allowed in the mirror")
            with open(path, "rb") as fh:
                scan_bytes(fh.read(), rel, regexes, hits)
    if hits:
        print("SECRET SCAN FAILED:", file=sys.stderr)
        for h in hits:
            print(f"  {h}", file=sys.stderr)
        sys.exit(1)
    print(f"  {count} files, {len(regexes)} patterns, nothing found")


# self test ----------------------------------------------------------------------------------

CASES = [
    ("kotlin", 'val u = "http://x.org" // c\n', 'val u = "http://x.org"\n'),
    ("kotlin", "/** doc */\nfun a() = 1\n", "fun a() = 1\n"),
    ("kotlin", "/* a /* nested */ b */\nval x = 1\n", "val x = 1\n"),
    ("kotlin", 'val r = """\n// not a comment\n\n\n/* nor */ ${f("//")} $x\n""" // gone\n',
     'val r = """\n// not a comment\n\n\n/* nor */ ${f("//")} $x\n"""\n'),
    ("kotlin", 'val s = "a ${ if (b) "//" else "/*" } c" /* d */\n', 'val s = "a ${ if (b) "//" else "/*" } c"\n'),
    ("kotlin", "val c = '\"' // q\nval d = '\\'' // e\n", "val c = '\"'\nval d = '\\''\n"),
    ("kotlin", "fun `url http://x`() {} // t\n", "fun `url http://x`() {}\n"),
    ("kotlin", "val a = 1/*x*/+/*y*/2\nval b = f(/*z*/c)\nval d = x/*w*/y\n",
     "val a = 1+2\nval b = f(c)\nval d = x y\n"),
    ("kotlin", "a()\n\n// one\n\n// two\n\nb()\n", "a()\n\nb()\n"),
    ("kotlin", "// Copyright 2026 X\n// Licensed under Apache\n\npackage p\n// drop\nval x = 1\n",
     "// Copyright 2026 X\n// Licensed under Apache\n\npackage p\nval x = 1\n"),
    ("kotlin", "// note\n\npackage p\n", "package p\n"),
    ("kotlin", 'val q = """a""""  // four quotes\n', 'val q = """a""""\n'),
    ("kotlin", 'val n = "${"${x}"}" // n\n', 'val n = "${"${x}"}"\n'),
    ("kotlin", "/** sample */\nfun a() {\n    // #region connect\n    val x = 1 // why\n    //#endregion connect\n"
     "    val y = 2 // #region trailing\n    /* #region block */\n}\n",
     "fun a() {\n    // #region connect\n    val x = 1\n    //#endregion connect\n    val y = 2\n}\n"),
    ("js", 'const a = "//x"; // c\nconst r = /^\\/api\\//; /* b */\nconst k = /[/]"/g.test(a) // t\n',
     'const a = "//x";\nconst r = /^\\/api\\//;\nconst k = /[/]"/g.test(a)\n'),
    ("js", "const t = `u ${f(`//${'`'}`)} //` // d\nconst q = (x) / 2 / y // e\nreturn /a/.x\n",
     "const t = `u ${f(`//${'`'}`)} //`\nconst q = (x) / 2 / y\nreturn /a/.x\n"),
    ("css", '/* head */\na { background: url("//x") } /* t */\nb{c:d}\n', 'a { background: url("//x") }\nb{c:d}\n'),
    ("vue", '<template><!-- c --><a>{{ x }}</a></template>\n<script setup lang="ts">\n// s\nconst a = 1 /* b */\n'
     "</script>\n<style>\n/* st */\n.a { color: red }\n</style>\n",
     '<template><a>{{ x }}</a></template>\n<script setup lang="ts">\nconst a = 1\n</script>\n<style>\n.a { color: red }\n</style>\n'),
    ("xml", '<?xml version="1.0"?>\n<!-- c -->\n<a b="<!-- no -->">t<!-- x -->u<![CDATA[<!-- k -->]]></a>\n',
     '<?xml version="1.0"?>\n<a b="<!-- no -->">tu<![CDATA[<!-- k -->]]></a>\n'),
    ("c", '#include "a.h" // x\nconst char *u = "//"; /* b */\nchar c = \'/\'; // \\\n  still comment\nint d;\n',
     '#include "a.h"\nconst char *u = "//";\nchar c = \'/\';\nint d;\n'),
    ("toml", '# head\n[x]\na = "#no" # yes\nb = \'\'\'\n# keep\n\'\'\'\n', '[x]\na = "#no"\nb = \'\'\'\n# keep\n\'\'\'\n'),
    ("pro", "# rules\n-keep class a.B { *; } # why\n", "-keep class a.B { *; }\n"),
    ("cmake", '# c\nset(A "x # y") # z\n#[[ block\n]]\nadd(a)\n', 'set(A "x # y")\nadd(a)\n'),
    ("properties", "#Date\na=b#c\nd=e\\\n#f\n", "a=b#c\nd=e\\\n#f\n"),
]


def cmd_selftest():
    bad = 0
    for lang, src, want in CASES:
        got, _, _ = strip_text(src, lang)
        if got != want:
            bad += 1
            print(f"selftest {lang}: {src!r}\n  want {want!r}\n  got  {got!r}", file=sys.stderr)
    if bad:
        sys.exit(f"selftest: {bad} of {len(CASES)} failed")
    print(f"  stripper self test: {len(CASES)} cases pass")


def main(argv):
    if not argv:
        sys.exit(__doc__)
    cmd, args = argv[0], argv[1:]
    if cmd == "prune" and len(args) == 2:
        cmd_prune(*args)
    elif cmd == "strip" and len(args) == 1:
        cmd_strip(args[0])
    elif cmd == "selftest":
        cmd_selftest()
    elif cmd == "scan" and len(args) >= 2 and args[1] == "--values":
        cmd_scan(args[0], args[2:])
    elif cmd == "fill" and len(args) >= 2:
        cmd_fill(args[0], args[1], args[2:])
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
