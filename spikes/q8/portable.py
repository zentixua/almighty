#!/usr/bin/env python3
"""SPIKE Q8: export Almighty's state (config/almighty and <world>/almighty) as a zip with a manifest, and import it.

Left out: secrets (token, agents/*.token, oauth/, voice.key), the journal (changes/: block records only mean anything
with the world's own blocks), and write temp files. The manifest lists every file with its SHA-256 and the UUIDs it
mentions, so an import can say whose identities it carries.

  portable.py export <server_dir> <world_name> <out.zip>
  portable.py import <in.zip> <server_dir> <world_name>
"""
import hashlib, json, re, sys, zipfile
from pathlib import Path

SECRET = [re.compile(p) for p in (r"^config/token$", r"^config/agents/.*\.token$", r"^config/oauth/", r"^config/voice\.key$")]
WORLD_ONLY = [re.compile(p) for p in (r"^world/changes/",)]
TEMP = re.compile(r"\.(tmp|bad)$")
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", re.I)


def roots(server: Path, world: str):
    return {"config": server / "config" / "almighty", "world": server / world / "almighty"}


def export(server: Path, world: str, out: Path):
    manifest = {"format": 1, "files": [], "left_out": []}
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name, root in roots(server, world).items():
            if not root.is_dir():
                continue
            for f in sorted(p for p in root.rglob("*") if p.is_file()):
                rel = f"{name}/{f.relative_to(root).as_posix()}"
                why = "secret" if any(r.search(rel) for r in SECRET) else "journal (stays with its world)" if any(r.search(rel) for r in WORLD_ONLY) else "temp" if TEMP.search(rel) else None
                if why:
                    manifest["left_out"].append({"path": rel, "why": why})
                    continue
                data = f.read_bytes()
                uuids = sorted(set(u.lower() for u in UUID.findall(data.decode("utf-8", "replace"))))
                manifest["files"].append({"path": rel, "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data), "uuids": uuids})
                z.writestr(rel, data)
        z.writestr("manifest.json", json.dumps(manifest, indent=1))
    print(json.dumps({"files": len(manifest["files"]), "left_out": manifest["left_out"], "bytes": out.stat().st_size}, indent=1))


def import_(src: Path, server: Path, world: str):
    with zipfile.ZipFile(src) as z:
        manifest = json.loads(z.read("manifest.json"))
        r = roots(server, world)
        for entry in manifest["files"]:
            name, rel = entry["path"].split("/", 1)
            data = z.read(entry["path"])
            assert hashlib.sha256(data).hexdigest() == entry["sha256"], entry["path"]
            dest = r[name] / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
    uuids = sorted(set(u for e in manifest["files"] for u in e["uuids"]))
    print(json.dumps({"imported": len(manifest["files"]), "uuids": uuids}, indent=1))


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "export":
        export(Path(sys.argv[2]), sys.argv[3], Path(sys.argv[4]))
    elif cmd == "import":
        import_(Path(sys.argv[2]), Path(sys.argv[3]), sys.argv[4])
