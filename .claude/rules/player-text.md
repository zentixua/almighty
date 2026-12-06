---
paths:
  - "README*.md"
  - "docs/guide/**"
  - "docs/store/**"
  - "docs/releases/**"
  - "src/main/resources/assets/almighty/lang/**"
  - "src/main/resources/data/almighty/almighty/notes/**"
  - "src/main/resources/data/almighty/almighty/gm/**"
  - "src/main/resources/data/almighty/almighty/roles/**"
  - "plugin/**"
---

# Players' and agents' text

- Player-facing text exists in English and Russian: the public docs (README, `docs/guide`, release notes, store pages)
  as `<name>.md` and `<name>.ru.md`, the interface as `en_us`/`ru_ru` lang keys: change both. No mixing inside one file.
- Notes, the base, roles, the plugin and `docs/store/listing.md` are agent or internal text: English only.
- Every player-facing string is a lang key; numbers in game text use `Locale.ROOT`.
- Store pages are assembled from `docs/store/description.md` and `description.ru.md` by `scripts/store.py` (CI `--check`).
- `plugin/almighty/skills/` is generated from the notes in `src/main/resources/data/almighty/almighty/notes/` and
  `gm/base.md` by `scripts/export_skills.py` (CI `--check`): edit the notes, then run it.
- `gm/base.md` is byte-stable (every mind's system prompt, read by the host at `notes/almighty/base.md`); `NotesTest.basePinned`
  pins its hash: the base is accepted by the paper measurement and the live one (`tools/live`), never by a replay. No shipped text withholds an action by its kind
  (`NotesTest.noShippedTextWithholdsByKind`). Details: [knowledge.md](../../docs/architecture/knowledge.md).
- `docs/guide/tools.md` is generated from `tools.json` by `scripts/gen_tools_md.py`.
