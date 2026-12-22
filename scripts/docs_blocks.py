#!/usr/bin/env python3
"""Generated blocks in the docs: facts the build already holds, written into the pages from it.

    python3 scripts/docs_blocks.py           rewrite every block from its source
    python3 scripts/docs_blocks.py --check   fail if a block is stale or missing (docs_check.py runs it)

A block is the text between <!-- generated:<name> --> and <!-- /generated -->, on its own lines (a table, store lines)
or inline (a version number in a sentence); the page's language picks the words (docs/ru/, *.ru.md: Russian).
Blocks:
- requirements: the table Minecraft | Loader | Java | Jar, one row per node, from versions/<node>/gradle.properties
  (minecraft_version, java_version, neo_version_min (else neo_version) or fabric_loader_version and fabric_api_version: the minimum the jar's
  metadata declares, neoforge.mods.toml's [${neo_version_min},) and fabric.mod.json's >=);
- requirements-store: the same, one bold line per Minecraft version, for the store descriptions (store.py drops the
  markers from the assembled pages);
- host-node: the GM host's minimum Node.js, from mcp/gm/host/package.json engines.node (">=X").
REQUIRED names the pages that must carry each block, so deleting the markers fails the check too.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BLOCK = re.compile(r"<!-- generated:([a-z-]+) -->(.*?)<!-- /generated -->", re.S)
FABRIC_API = "[Fabric API](https://modrinth.com/mod/fabric-api)"
REQUIRED = {
    "requirements": ("README.md", "README.ru.md", "docs/install/README.md", "docs/ru/install/README.md"),
    "requirements-store": ("publish/store/description.md", "publish/store/description.ru.md"),
    "host-node": ("docs/install/gm-host.md", "docs/ru/install/gm-host.md", "docs/install/README.md",
                  "docs/ru/install/README.md", "README.md", "README.ru.md"),
}
WORDS = {
    "en": {"loader": "Loader", "newer": "or newer", "with": "with", "or": "or", "version": "version"},
    "ru": {"loader": "Загрузчик", "newer": "или новее", "with": "с", "or": "или", "version": "версия"},
}


def properties(path: Path) -> dict:
    """key=value lines of a gradle.properties (plain tokens; # comments)."""
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            out[key.strip()] = value.strip()
    return out


def version_key(v: str):
    """Sortable parts of a version: numbers before text at the same place (26.4-pre1 beside 26.4 compares)."""
    return tuple((0, int(p), "") if p.isdigit() else (1, 0, p) for p in re.split(r"[.+-]", v))


def nodes(root: Path = ROOT) -> list:
    """One dict per node: minecraft, loader (neoforge, fabric), java and the loader minimums, in reading order."""
    out = []
    for d in sorted((root / "versions").iterdir()):
        if not (d / "gradle.properties").is_file():
            continue
        p = properties(d / "gradle.properties")
        loader = d.name.rsplit("-", 1)[1]
        n = {"name": d.name, "minecraft": p["minecraft_version"], "loader": loader, "java": p["java_version"]}
        if loader == "neoforge":
            n["neoforge"] = p.get("neo_version_min", p["neo_version"])
        else:
            n["fabric_loader"] = p["fabric_loader_version"]
            n["fabric_api"] = p["fabric_api_version"].split("+")[0]
        out.append(n)
    return sorted(out, key=lambda n: (version_key(n["minecraft"]), n["loader"] != "neoforge"))


def loader_cell(n: dict, w: dict, store: bool) -> str:
    newer = "+" if store else " " + w["newer"]
    if n["loader"] == "neoforge":
        return f"NeoForge {n['neoforge']}{newer}"
    api = "Fabric API" if store else FABRIC_API
    sep = " " if store else ", "
    return f"Fabric Loader {n['fabric_loader']}{newer}{sep}{w['with']} {api} {n['fabric_api']}{newer}"


def requirements(lang: str, root: Path = ROOT) -> str:
    w = WORDS[lang]
    rows = [f"| Minecraft | {w['loader']} | Java | Jar |", "|---|---|---|---|"]
    for n in nodes(root):
        jar = f"`almighty-<{w['version']}>+{n['name']}.jar`"
        rows.append(f"| {n['minecraft']} | {loader_cell(n, w, False)} | {n['java']} | {jar} |")
    return "\n".join(rows)


def requirements_store(lang: str, root: Path = ROOT) -> str:
    w = WORDS[lang]
    groups = {}
    for n in nodes(root):
        groups.setdefault(n["minecraft"], []).append(n)
    lines = []
    for mc, group in groups.items():
        javas = {n["java"] for n in group}
        if len(javas) != 1:
            raise ValueError(f"Minecraft {mc}: loaders need different Java ({sorted(javas)}); one line cannot say it")
        loaders = f" {w['or']} ".join(loader_cell(n, w, True) for n in group)
        lines.append(f"**Minecraft {mc} · {loaders} · Java {javas.pop()}**")
    return "\n\n".join(lines)


def host_node(lang: str, root: Path = ROOT) -> str:
    engines = json.loads((root / "mcp/gm/host/package.json").read_text(encoding="utf-8"))["engines"]["node"]
    m = re.fullmatch(r">=\s*([0-9]+(?:\.[0-9]+)*)", engines)
    if not m:
        raise ValueError(f"mcp/gm/host/package.json engines.node {engines!r} is not \">=X\"")
    return m.group(1)


RENDER = {"requirements": requirements, "requirements-store": requirements_store, "host-node": host_node}


def language(path: str) -> str:
    return "ru" if path.startswith("docs/ru/") or path.endswith(".ru.md") else "en"


def render(name: str, lang: str, inline: bool, root: Path = ROOT) -> str:
    body = RENDER[name](lang, root)
    return body if inline else "\n" + body + "\n"


def rewrite(path: str, text: str, root: Path = ROOT):
    """(new text, errors): every block of the page rendered again."""
    errors = []

    def sub(m):
        name = m.group(1)
        if name not in RENDER:
            errors.append(f"{path}: unknown generated block {name}")
            return m.group(0)
        inline = "\n" not in m.group(2)
        return f"<!-- generated:{name} -->{render(name, language(path), inline, root)}<!-- /generated -->"
    return BLOCK.sub(sub, text), errors


def pages(root: Path = ROOT) -> list:
    out = {p for paths in REQUIRED.values() for p in paths}
    for pattern in ("README*.md", "docs/**/*.md", "publish/store/description*.md"):
        for f in root.glob(pattern):
            if "<!-- generated:" in f.read_text(encoding="utf-8"):
                out.add(f.relative_to(root).as_posix())
    return sorted(out)


def check(root: Path = ROOT) -> list:
    errors = []
    for path in pages(root):
        f = root / path
        if not f.is_file():
            errors.append(f"{path}: missing (it carries generated blocks)")
            continue
        text = f.read_text(encoding="utf-8")
        new, errs = rewrite(path, text, root)
        errors += errs
        if new != text:
            errors.append(f"{path}: a generated block is stale: run python3 scripts/docs_blocks.py")
        names = {m.group(1) for m in BLOCK.finditer(text)}
        for name, required in REQUIRED.items():
            if path in required and name not in names:
                errors.append(f"{path}: no <!-- generated:{name} --> block")
    return errors


def main(argv) -> int:
    if "--check" in argv:
        errors = check()
        for e in errors:
            print(f"docs: {e}", file=sys.stderr)
        return 1 if errors else 0
    for path in pages():
        f = ROOT / path
        if f.is_file():
            new, errors = rewrite(path, f.read_text(encoding="utf-8"))
            for e in errors:
                print(f"docs: {e}", file=sys.stderr)
            f.write_text(new, encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
