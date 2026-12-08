#!/usr/bin/env python3
"""Store pages (publish/store): assemble the Modrinth and CurseForge pages and check the listing.

    python3 scripts/store.py           write publish/store/modrinth.md and publish/store/curseforge.md
    python3 scripts/store.py --check   fail if they are stale or the listing is inconsistent (CI)

Sources: description.md (English, with the images) and description.ru.md (the full Russian text, without images).
A page is the English text, a rule, then the Russian text, as on Incoming's pages. The CurseForge page differs only
in its header banner and in links to other mods' CurseForge pages. Checks: both pages are current and the Modrinth
page is within its 65,536 characters; modrinth.json: summary length (and the same summary in listing.md), known
categories, links to this repository, wiki_url at the docs home, the icon, CurseForge avatar (400x400) and gallery
files exist within Modrinth's size limits, one featured image, captions present; the two banners exist at their brand
sizes; images and links to this repository are relative links to files here, and the pages get them as URLs at the
release tag v<mod_version>, or at main while that tag exists without a linked file (choose_ref; every linked file is
checked at the tag); other links absolute https; no HTML; the Russian text has the same headings and no images.
Needs the release tag fetched (git fetch --tags) when it exists.
"""
import json
import os
import re
import struct
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STORE = ROOT / "publish/store"


def mod_version() -> str:
    text = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    return re.search(r"^mod_version=(\S+)", text, re.M).group(1)


REPO = "zentixua/almighty"
TAG = "v" + mod_version()
WIKI = "docs/README.md"
MODRINTH_BANNER_PATH = "publish/brand/store/modrinth-banner-1920x480.png"
CURSEFORGE_BANNER_PATH = "publish/brand/store/curseforge-header-1600x400.png"


def git(*args) -> subprocess.CompletedProcess:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, timeout=60)


def at_ref(ref: str, path: str) -> bool:
    return git("cat-file", "-e", f"{ref}:{path}").returncode == 0


def linked_paths() -> list:
    """Every repository file the pages and fields link: the sources' relative links and images, wiki_url, banners."""
    paths = {WIKI, MODRINTH_BANNER_PATH, CURSEFORGE_BANNER_PATH}
    for name in ("description.md", "description.ru.md"):
        for _, _, target in LINK.findall((STORE / name).read_text(encoding="utf-8")):
            if repo_path(target):
                paths.add(repo_path(target))
    return sorted(paths)


def choose_ref():
    """The ref the pages link (returns ref, error): the release tag v<mod_version>, so a published page keeps showing
    the files of its release while main moves them. A tag not made yet is made from this tree at release, so it gets
    the tag. A tag that exists but lacks a linked file (the version was released before the file moved here, and
    mod_version is bumped only at release) gets main instead: a link to main can go stale later, a link to a missing
    file is dead now."""
    if git("rev-parse", "-q", "--verify", f"refs/tags/{TAG}^{{commit}}").returncode != 0:
        remote = git("ls-remote", "--tags", "origin", f"refs/tags/{TAG}")
        if remote.returncode == 0 and remote.stdout.strip():
            return TAG, f"tag {TAG} exists on origin but not here: git fetch origin tag {TAG}"
        return TAG, None
    if all(at_ref(TAG, path) for path in linked_paths()):
        return TAG, None
    return "main", None


LINK = re.compile(r"(!?)\[([^\]]*)\]\(([^)\s]+)\)")


def repo_path(target: str):
    """A relative link in a source (relative to publish/store) as a repository path, or None if it is absolute."""
    if re.match(r"^[a-z]+:", target) or target.startswith("#"):
        return None
    path = os.path.normpath(os.path.join("publish/store", target.split("#")[0]))
    return path.replace(os.sep, "/")


REF, REF_ERROR = choose_ref()
RAW = f"https://raw.githubusercontent.com/{REPO}/{REF}/"
BLOB = f"https://github.com/{REPO}/blob/{REF}/"
MODRINTH_BANNER = RAW + MODRINTH_BANNER_PATH
CURSEFORGE_BANNER = RAW + CURSEFORGE_BANNER_PATH
# Other mods' pages: Modrinth URL → CurseForge URL.
MOD_PAGES = {
    "https://modrinth.com/mod/immersive-aircraft": "https://www.curseforge.com/minecraft/mc-mods/immersive-aircraft",
    "https://modrinth.com/mod/sable": "https://www.curseforge.com/minecraft/mc-mods/sable",
    "https://modrinth.com/mod/open-parties-and-claims":
        "https://www.curseforge.com/minecraft/mc-mods/open-parties-and-claims",
    "https://modrinth.com/mod/fabric-api": "https://www.curseforge.com/minecraft/mc-mods/fabric-api",
}
# Modrinth's current mod categories (GET https://api.modrinth.com/v2/tag/category, 27.11.2026).
MODRINTH_CATEGORIES = {
    "adventure", "cursed", "decoration", "economy", "equipment", "food", "game-mechanics", "library", "magic",
    "management", "minigame", "mobs", "optimization", "social", "storage", "technology", "transportation",
    "utility", "worldgen",
}
ICON_LIMIT = 512 * 1024          # Modrinth project icon (the limit modrinth.sh enforces)
GALLERY_LIMIT = 5 * 1024 * 1024  # Modrinth gallery image
MODRINTH_BODY_LIMIT = 65536      # Modrinth project body, characters

SEPARATOR = "\n---\n\n"


def modrinth_page(en: str, ru: str) -> str:
    return en.rstrip("\n") + "\n" + SEPARATOR + ru


def curseforge(text: str) -> str:
    text = text.replace(MODRINTH_BANNER, CURSEFORGE_BANNER)
    for modrinth, cf in MOD_PAGES.items():
        text = text.replace(f"({modrinth})", f"({cf})")
    return text


def absolute(text: str) -> str:
    """Relative links become blob URLs at REF, relative images raw URLs at it."""
    def sub(m):
        bang, label, target = m.groups()
        path = repo_path(target)
        if path is None:
            return m.group(0)
        frag = "#" + target.split("#", 1)[1] if "#" in target else ""
        return f"{bang}[{label}]({(RAW if bang else BLOB) + path}{frag})"
    return LINK.sub(sub, text)


# The markers of a generated block (scripts/docs_blocks.py): the stores get only what is between them.
GENERATED_MARK = re.compile(r"^<!-- (?:generated:[a-z-]+|/generated) -->\n|<!-- (?:generated:[a-z-]+|/generated) -->", re.M)


def source(name: str) -> str:
    return GENERATED_MARK.sub("", (STORE / name).read_text(encoding="utf-8"))


def pages() -> dict:
    en = absolute(source("description.md"))
    ru = absolute(source("description.ru.md"))
    page = modrinth_page(en, ru)
    return {"modrinth.md": page, "curseforge.md": curseforge(page)}


def png_size(path: Path):
    head = path.read_bytes()[:24]
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    return struct.unpack(">II", head[16:24])


def check() -> list:
    errors = []
    meta = json.loads((STORE / "modrinth.json").read_text(encoding="utf-8"))
    summary = meta.get("description", "")
    if not 1 <= len(summary) <= 256:
        errors.append(f"modrinth.json: summary is {len(summary)} characters (1 to 256)")
    listing = (STORE / "listing.md").read_text(encoding="utf-8")
    if f"({len(summary)} of 256 characters" not in listing or summary not in listing:
        errors.append(f"listing.md: summary or its length ({len(summary)} of 256 characters) differs from modrinth.json")
    cats = meta.get("categories", []) + meta.get("additional_categories", [])
    for c in cats:
        if c not in MODRINTH_CATEGORIES:
            errors.append(f"modrinth.json: unknown category {c}")
    if len(meta.get("categories", [])) > 3:
        errors.append("modrinth.json: at most 3 featured categories")
    for key in ("source_url", "issues_url", "wiki_url"):
        if meta.get(key) and not meta[key].startswith("https://github.com/zentixua/almighty"):
            errors.append(f"modrinth.json: {key} is not this repository")
    if meta.get("wiki_url") != BLOB + WIKI:
        errors.append(f"modrinth.json: wiki_url is not {BLOB + WIKI}: run python3 scripts/store.py")
    if not (ROOT / WIKI).is_file():
        errors.append(f"modrinth.json: wiki_url: {WIKI} does not exist")
    if REF_ERROR:
        errors.append(REF_ERROR)
    elif REF == TAG and git("rev-parse", "-q", "--verify", f"refs/tags/{TAG}").returncode == 0:
        for path in linked_paths():
            if not at_ref(TAG, path):
                errors.append(f"{path} is linked at {TAG} but not in that tag")

    files = [(meta["icon"], ICON_LIMIT)] + [(g["file"], GALLERY_LIMIT) for g in meta.get("gallery", [])]
    if meta.get("curseforge_avatar"):
        files.append((meta["curseforge_avatar"], ICON_LIMIT))
    for name, limit in files:
        path = ROOT / name
        if not path.is_file():
            errors.append(f"modrinth.json: {name} does not exist")
        elif path.stat().st_size > limit:
            errors.append(f"modrinth.json: {name} is over {limit // 1024} KiB")
    if meta.get("curseforge_avatar") and (ROOT / meta["curseforge_avatar"]).is_file():
        if png_size(ROOT / meta["curseforge_avatar"]) != (400, 400):
            errors.append("modrinth.json: the CurseForge avatar must be a 400x400 PNG")
    featured = [g for g in meta.get("gallery", []) if g.get("featured")]
    if len(featured) != 1:
        errors.append("modrinth.json: exactly one gallery image must be featured")
    for g in meta.get("gallery", []):
        if not g.get("title") or len(g["title"]) > 255:
            errors.append(f"modrinth.json: {g['file']} needs a title of at most 255 characters")
        if g.get("description") and len(g["description"]) > 2048:
            errors.append(f"modrinth.json: {g['file']} description is over 2048 characters")

    for name in ("description.md", "description.ru.md"):
        text = (STORE / name).read_text(encoding="utf-8")
        for bang, _, url in LINK.findall(text):
            path = repo_path(url)
            if bang and name == "description.ru.md":
                errors.append(f"{name}: image {url}: images belong to the English part only")
            elif bang and path is None:
                errors.append(f"{name}: image {url} is not a relative link to a file in the repository")
            elif path is None and not url.startswith("https://"):
                errors.append(f"{name}: link {url} is neither relative nor absolute https")
            elif path is not None and not (ROOT / path).exists():
                errors.append(f"{name}: link {url} has no file in the repository")
        if re.search(r"<[A-Za-z/]", re.sub(r"`[^`]*`", "", text)):
            errors.append(f"{name}: HTML (the CurseForge editor documents none; use Markdown)")

    def headings(name):
        return re.findall(r"^(#{1,3}) ", (STORE / name).read_text(encoding="utf-8"), re.M)
    if headings("description.md") != headings("description.ru.md"):
        errors.append("description.ru.md: its sections differ from description.md")

    # The banners at the top of the pages: present, PNG, the brand sizes (whole-factor pixel art).
    for url, size in ((MODRINTH_BANNER, (1920, 480)), (CURSEFORGE_BANNER, (1600, 400))):
        path = ROOT / url[len(RAW):]
        if not path.is_file() or png_size(path) != size:
            errors.append(f"{url[len(RAW):]}: missing or not a {size[0]}x{size[1]} PNG")

    for name, text in pages().items():
        if name == "modrinth.md" and len(text) > MODRINTH_BODY_LIMIT:
            errors.append(f"modrinth.md is {len(text)} characters, over Modrinth's {MODRINTH_BODY_LIMIT}")
        if not (STORE / name).is_file() or (STORE / name).read_text(encoding="utf-8") != text:
            errors.append(f"{name} is stale: run python3 scripts/store.py")
    return errors


def main() -> int:
    if REF_ERROR:
        print(f"store: {REF_ERROR}", file=sys.stderr)
        return 1
    if "--check" in sys.argv[1:]:
        errors = check()
        for e in errors:
            print(f"store: {e}", file=sys.stderr)
        return 1 if errors else 0
    for name, text in pages().items():
        (STORE / name).write_text(text, encoding="utf-8")
        print(f"wrote publish/store/{name}")
    meta = json.loads((STORE / "modrinth.json").read_text(encoding="utf-8"))
    meta["wiki_url"] = BLOB + WIKI
    (STORE / "modrinth.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print("wrote the wiki_url of publish/store/modrinth.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
