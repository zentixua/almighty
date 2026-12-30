#!/usr/bin/env python3
"""Checks of the public docs (docs/) that links and lint do not cover; .github/workflows/docs.yml runs it.

    python3 scripts/docs_check.py              check the tree
    python3 scripts/docs_check.py --pr BASE    also check the files a pull request changes against BASE (a git ref)

Layout: English pages at docs/<path>.md, their Russian twins at docs/ru/<path>.md;
EN_ONLY pages have no twin. Checks:
- twins: every English page has its Russian twin and every Russian page an English one (no silent English fallback
  inside the Russian docs, and no Russian page of an English-only one);
- language line: right after the H1 (or first, in a page without one, like release notes), English pages say
  "English · [Русский](<twin>)", Russian ones "[English](<twin>) · Русский", linking the twin; English-only pages
  have none;
- structure: twins have the same number of headings at each level, table rows, fenced code blocks and images;
  a code block either equals its English one or is translated (has Cyrillic); relative links point at the same
  pages (a Russian page links the Russian twin of an English page, or an English-only page, or the same file
  outside docs/);
- language: no Cyrillic in English pages outside code and quotes (the language line aside), some in Russian ones;
- images under docs/ are at most 300 KB and 1600 px wide;
- navigation: every page is listed by its folder index (the nearest README.md above it: its own folder's, else a
  parent's, up to docs/README.md and docs/ru/README.md), and no relative link leaves docs/ (the published site has
  only docs/; a file outside it is linked by its absolute GitHub URL);
- the changelog pair docs/releases/unreleased.md and docs/ru/releases/unreleased.md exists;
- generated blocks (scripts/docs_blocks.py: the requirements tables and the host's Node.js) are current;
- links from code to the docs resolve, file and anchor (GitHub's heading slug): a lang file's *.page keys (en_us in
  docs/, ru_ru in docs/ru/: ua.zentix.almighty.Docs builds the URL at the jar's release tag), Docs.url("<page>")
  literals in the mod's source, and github.com/zentixua/almighty/blob/main/ URLs in src/, mcp/, plugin/, .github/
  and the store descriptions;
- with --pr: a pull request that changes one twin changes the other, unless its body (environment PR_BODY) has
  the line "Docs-twin: none" (a typo fixed in one language); and a pull request into main (environment PR_INTO)
  that changes the mod, the GM host or the plugin (CHANGELOG_SOURCES) adds its line to both unreleased.md files, unless
  its body has the line "Changelog: none" (no change an owner, a player or an agent sees).
What it cannot check (said here, as the review round reads it): whether the text is true and the translation
faithful.
"""
import os
import re
import struct
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOCS = "docs"
RU = "docs/ru"
# English only: developer pages, the generated tool list (the agent's own text) and, until it is split, the
# developer overview.
EN_ONLY = (re.compile(r"^docs/develop/"), re.compile(r"^docs/reference/tools\.md$"))
# The changelog of the next release (Keep a Changelog's "Unreleased"), and the sources whose changes need a line in it.
UNRELEASED = ("docs/releases/unreleased.md", "docs/ru/releases/unreleased.md")
# versions/<node>/gradle.properties holds the minimum loader versions, a requirement owners see; mcp/almighty.py is
# the CLI and stdio relay.
CHANGELOG_SOURCES = ("src/main/", "mcp/gm/host/src/", "plugin/", "mcp/almighty.py")
CHANGELOG_FILES = re.compile(r"^versions/[^/]+/gradle\.properties$")
IMAGE_BYTES = 300 * 1024
IMAGE_WIDTH = 1600
CYRILLIC = re.compile(r"[А-Яа-яЁё]")
EN_LINE = "English · [Русский]({})"
RU_LINE = "[English]({}) · Русский"


def en_only(path: str) -> bool:
    return any(p.search(path) for p in EN_ONLY)


def twin(path: str):
    """The other language's path of a page, or None for an English-only page."""
    if path.startswith(RU + "/"):
        return DOCS + path[len(RU):]
    if en_only(path):
        return None
    return RU + path[len(DOCS):]


def rel(src: str, dst: str) -> str:
    return os.path.relpath(dst, os.path.dirname(src)).replace(os.sep, "/")


FENCE = re.compile(r"^(\s*)(`{3,}|~{3,})")


def split_code(text: str):
    """(prose lines, code blocks): fenced blocks out of the prose; inline code spans blanked."""
    prose, blocks, cur, fence = [], [], None, None
    for line in text.split("\n"):
        m = FENCE.match(line)
        if cur is None and m:
            cur, fence = [], m.group(2)[0] * len(m.group(2))
            prose.append("")
        elif cur is not None and line.strip().startswith(fence):
            blocks.append("\n".join(cur))
            cur = None
            prose.append("")
        elif cur is not None:
            cur.append(line)
            prose.append("")
        else:
            prose.append(re.sub(r"`+[^`]*`+", "``", line))
    return prose, blocks


LINK = re.compile(r"(!?)\[(?:[^\]\[]|\[[^\]]*\])*\]\(\s*<?([^)\s>]+)>?(?:\s+\"[^\"]*\")?\s*\)")
HTML_SRC = re.compile(r"<(?:img|a)\s[^>]*?(?:src|href)=\"([^\"]+)\"")


def links(prose):
    """(is_image, target) of every Markdown link and HTML img/a in prose lines."""
    text = "\n".join(prose)  # a link's text may wrap onto the next line
    out = [(bool(m.group(1)), m.group(2)) for m in LINK.finditer(text)]
    out += [(text[m.start():m.start() + 4] == "<img", m.group(1)) for m in HTML_SRC.finditer(text)]
    return out


def is_relative(target: str) -> bool:
    return not re.match(r"^[a-zA-Z][a-zA-Z0-9+.-]*:", target) and not target.startswith("#")


def resolve(page: str, target: str) -> str:
    return os.path.normpath(os.path.join(os.path.dirname(page), target.split("#")[0])).replace(os.sep, "/")


def structure(text: str) -> dict:
    prose, blocks = split_code(text)
    headings = {}
    for line in prose:
        m = re.match(r"^(#{1,6})\s", line)
        if m:
            headings[len(m.group(1))] = headings.get(len(m.group(1)), 0) + 1
    rows = sum(1 for line in prose if re.match(r"^\s*\|", line))
    images = sum(1 for img, _ in links(prose) if img)
    return {"headings": headings, "table rows": rows, "code blocks": len(blocks), "images": images}


def language_line(text: str):
    """(line number, text) of the language line: the first non-blank line after the H1, or the first line."""
    lines = text.split("\n")
    start = 0
    for i, line in enumerate(lines):
        if line.strip():
            start = i + 1 if line.startswith("# ") else i
            break
    for i in range(start, len(lines)):
        if lines[i].strip():
            return i + 1, lines[i].strip()
    return None, ""


def check_page(path: str, text: str, pages: set) -> list:
    errors = []
    other = twin(path)
    ru = path.startswith(RU + "/")
    if other is None:
        n, line = language_line(text)
        if "[Русский]" in line or "[English]" in line:
            errors.append(f"{path}:{n}: an English-only page has no language line")
    else:
        if other not in pages:
            errors.append(f"{path}: no {'English' if ru else 'Russian'} twin {other}")
        want = (RU_LINE if ru else EN_LINE).format(rel(path, other))
        n, line = language_line(text)
        if line != want:
            errors.append(f"{path}:{n or 1}: the language line should be: {want}")
    prose, _ = split_code(text)
    body = "\n".join(prose).replace("Русский", "")
    if not ru:
        # Quoted Russian words (a name players type) are examples, not untranslated text.
        for i, line in enumerate(prose):
            if CYRILLIC.search(re.sub(r'"[^"]*"', "", line.replace("Русский", ""))):
                errors.append(f"{path}:{i + 1}: Cyrillic in an English page")
                break
    if ru and not CYRILLIC.search(body):
        errors.append(f"{path}: no Russian text in a Russian page")
    return errors


def comparable_target(page: str, target: str):
    """A relative link's target as the English side sees it (Russian pages map to their English twins)."""
    path = resolve(page, target)
    if path.startswith(RU + "/"):
        path = DOCS + path[len(RU):]
    return path


def check_twins(en: str, en_text: str, ru: str, ru_text: str) -> list:
    errors = []
    a, b = structure(en_text), structure(ru_text)
    for key in a:
        if a[key] != b[key]:
            errors.append(f"{ru}: {key} differ from {en} ({b[key]} against {a[key]})")
    _, en_blocks = split_code(en_text)
    _, ru_blocks = split_code(ru_text)
    for i, (x, y) in enumerate(zip(en_blocks, ru_blocks)):
        if x != y and not CYRILLIC.search(y):
            errors.append(f"{ru}: code block {i + 1} differs from {en} and is not a translation")
    en_links = {comparable_target(en, t) for _, t in links(split_code(en_text)[0]) if is_relative(t)}
    ru_links = {comparable_target(ru, t) for _, t in links(split_code(ru_text)[0]) if is_relative(t)}
    for t in sorted(en_links - ru_links):
        errors.append(f"{ru}: links no page for {t}, which {en} links")
    for t in sorted(ru_links - en_links):
        errors.append(f"{ru}: links {t}, which {en} does not")
    # A Russian page links the Russian twin where one exists, never the English page.
    for _, t in links(split_code(ru_text)[0]):
        if not is_relative(t):
            continue
        path = resolve(ru, t)
        if (path != en and path.endswith(".md") and path.startswith(DOCS + "/") and not path.startswith(RU + "/")
                and twin(path) is not None):
            errors.append(f"{ru}: links the English page {path}; link its Russian twin {twin(path)}")
    return errors


def png_size(path: Path):
    head = path.read_bytes()[:24]
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    return struct.unpack(">II", head[16:24])


def check_images(files) -> list:
    errors = []
    for f in files:
        p = ROOT / f
        if p.stat().st_size > IMAGE_BYTES:
            errors.append(f"{f}: {p.stat().st_size // 1024} KB, over {IMAGE_BYTES // 1024} KB")
        size = png_size(p) if f.endswith(".png") else None
        if size and size[0] > IMAGE_WIDTH:
            errors.append(f"{f}: {size[0]} px wide, over {IMAGE_WIDTH}")
    return errors


HOMES = (DOCS + "/README.md", RU + "/README.md")


def index_of(path: str, pages: set):
    """The folder index that lists a page: the nearest README.md above it (an index is listed by the next one up)."""
    if path in HOMES:
        return None
    d = os.path.dirname(path)
    if path.endswith("/README.md"):
        d = os.path.dirname(d)
    while d not in ("", "."):
        if f"{d}/README.md" in pages:
            return f"{d}/README.md"
        if d in (DOCS, RU):
            return None
        d = os.path.dirname(d)
    return None


def check_navigation(texts: dict) -> list:
    """Every page in its folder index; no relative link from docs/ to outside it."""
    pages = set(texts)
    errors = []
    listed = {}
    for path, text in texts.items():
        prose, _ = split_code(text)
        targets = [t for _, t in links(prose) if is_relative(t)]
        listed[path] = {resolve(path, t) for t in targets}
        for t in targets:
            if not resolve(path, t).startswith(DOCS + "/"):
                errors.append(f"{path}: links {t} relatively, outside docs/: use its absolute GitHub URL")
    for path in sorted(pages):
        if path in HOMES:
            continue
        index = index_of(path, pages)
        if index is None:
            errors.append(f"{path}: no folder index (README.md) lists it")
        elif path not in listed[index]:
            errors.append(f"{path}: not listed in its folder index {index}")
    return errors


def tracked(pattern: str) -> list:
    out = subprocess.run(["git", "ls-files", "--", pattern], cwd=ROOT, capture_output=True, text=True, check=True)
    return [f for f in out.stdout.split("\n") if f and (ROOT / f).is_file()]


def check_tree() -> list:
    pages = set(tracked("docs/*.md"))
    errors = check_navigation({p: (ROOT / p).read_text(encoding="utf-8") for p in pages})
    for path in sorted(pages):
        text = (ROOT / path).read_text(encoding="utf-8")
        errors += check_page(path, text, pages)
        if not path.startswith(RU + "/") and twin(path) in pages:
            ru = twin(path)
            errors += check_twins(path, text, ru, (ROOT / ru).read_text(encoding="utf-8"))
    for path in sorted(pages):
        if path.startswith(RU + "/") and en_only(DOCS + path[len(RU):]):
            errors.append(f"{path}: {DOCS + path[len(RU):]} is English only; it has no Russian page")
    for path in UNRELEASED:
        if path not in pages:
            errors.append(f"{path} is missing: the next release's changelog (start an empty one after a release)")
    images = [f for f in tracked("docs/*") if re.search(r"\.(png|jpe?g|gif|webp|svg)$", f, re.I)]
    return errors + check_images(images)


def slug(heading: str) -> str:
    """GitHub's anchor of a heading: links reduced to their text, lower case, punctuation but - and _ dropped,
    spaces as hyphens."""
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", heading.strip()).lower()
    return re.sub(r"[^\w\- ]", "", text).replace(" ", "-")


def anchors(text: str) -> set:
    """The anchors of a page's headings, outside fenced code (a repeated slug gets -1, -2, ... as on GitHub)."""
    out, seen, fence = set(), {}, None
    for line in text.split("\n"):
        m = FENCE.match(line)
        if fence is None and m:
            fence = m.group(2)[0] * len(m.group(2))
            continue
        if fence is not None:
            if line.strip().startswith(fence):
                fence = None
            continue
        h = re.match(r"^#{1,6}\s+(.*?)\s*#*\s*$", line)
        if h:
            base = slug(h.group(1))
            n = seen.get(base, 0)
            seen[base] = n + 1
            out.add(base if n == 0 else f"{base}-{n}")
    return out


def target_errors(where: str, path: str, anchor: str) -> list:
    f = ROOT / path
    if not f.is_file():
        return [f"{where}: {path} does not exist"]
    if anchor and path.endswith(".md") and anchor not in anchors(f.read_text(encoding="utf-8")):
        return [f"{where}: {path} has no heading #{anchor}"]
    return []


BLOB = re.compile(r"https://github\.com/zentixua/almighty/blob/main/([^\s)\"'<>`#]+)(?:#([^\s)\"'<>`]+))?")
DOCS_URL = re.compile(r"Docs\.url\(\s*\"([^\"]+)\"")
LANGS = {"en_us": DOCS, "ru_ru": RU}
LANG_DIR = "src/main/resources/assets/almighty/lang"
LINKING = ("src/*", "mcp/*", "plugin/*", ".github/*", "publish/store/description*.md")


def check_code_links() -> list:
    """Every docs page the mod, the host, the plugin or the issue forms link exists, with its anchor."""
    import json
    errors = []
    for lang, base in LANGS.items():
        f = f"{LANG_DIR}/{lang}.json"
        for key, value in json.loads((ROOT / f).read_text(encoding="utf-8")).items():
            if key.endswith(".page"):
                page, _, anchor = value.partition("#")
                errors += target_errors(f"{f} {key}", f"{base}/{page}", anchor)
    files = [f for pattern in LINKING for f in tracked(pattern) if not f.startswith("mcp/gm/host/node_modules/")]
    for f in sorted(set(files)):
        if not re.search(r"\.(java|json|md|yml|yaml|ts|js|py|toml|txt)$", f):
            continue
        text = (ROOT / f).read_text(encoding="utf-8", errors="replace")
        for n, line in enumerate(text.split("\n"), 1):
            for m in BLOB.finditer(line):
                errors += target_errors(f"{f}:{n}", m.group(1).rstrip(".,;:"), m.group(2) or "")
            if f.endswith(".java"):
                for m in DOCS_URL.finditer(line):
                    page, _, anchor = m.group(1).partition("#")
                    errors += target_errors(f"{f}:{n}", f"{DOCS}/{page}", anchor)
                    # The English anchor is for an English reader; the Russian page must exist all the same.
                    errors += target_errors(f"{f}:{n}", f"{RU}/{page}", "")
    return errors


def check_changelog(changed, body: str, into: str = "main") -> list:
    """A pull request into main changing the mod, the host or the plugin adds its line to both unreleased.md files, or says
    "Changelog: none". One into another branch does not: that branch joins main as a whole, with its lines."""
    if into != "main" or re.search(r"^Changelog: none\s*$", body or "", re.M):
        return []
    sources = sorted(f for f in changed if f.startswith(CHANGELOG_SOURCES) or CHANGELOG_FILES.match(f))
    if not sources:
        return []
    missing = [u for u in UNRELEASED if u not in set(changed)]
    if not missing:
        return []
    more = f" (and {len(sources) - 1} more)" if len(sources) > 1 else ""
    return [f"{sources[0]}{more} changed, but not {' and '.join(missing)}: add the change's"
            f" line, or say \"Changelog: none\" in the PR body if nobody sees it"]


def check_pr(changed, body: str) -> list:
    """A pull request changing one twin changes the other (unless the body says "Docs-twin: none")."""
    if re.search(r"^Docs-twin: none\s*$", body or "", re.M):
        return []
    changed = set(changed)
    errors = []
    for path in sorted(changed):
        if not path.startswith(DOCS + "/") or not path.endswith(".md"):
            continue
        other = twin(path)
        if other and (ROOT / other).is_file() and other not in changed:
            errors.append(f"{path} changed but its twin {other} did not (or say \"Docs-twin: none\" in the PR body)")
    return errors


def main(argv) -> int:
    sys.path.insert(0, str(ROOT / "scripts"))
    import docs_blocks
    errors = check_tree() + docs_blocks.check() + check_code_links()
    if "--pr" in argv:
        base = argv[argv.index("--pr") + 1]
        diff = subprocess.run(["git", "diff", "--name-only", f"{base}...HEAD"], cwd=ROOT, capture_output=True,
                              text=True, check=True)
        changed = diff.stdout.split()
        errors += check_pr(changed, os.environ.get("PR_BODY", ""))
        errors += check_changelog(changed, os.environ.get("PR_BODY", ""), os.environ.get("PR_INTO", "main"))
    for e in errors:
        print(f"docs: {e}", file=sys.stderr)
    if not errors:
        print("docs: twins, language lines, structure, images, generated blocks and links from code are consistent")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
