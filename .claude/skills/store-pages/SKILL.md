---
name: store-pages
description: Edit or publish Almighty's Modrinth and CurseForge pages (description sources, store.py, the publish workflow). Publishing needs Artem's own word.
---

# Store pages

- Sources: `publish/store/description.md` and `description.ru.md` (English, then Russian), assembled by `scripts/store.py`;
  fields in `publish/store/modrinth.json`; layout and procedure in `publish/store/listing.md` (the popular-mod layout);
  CurseForge notes in `publish/store/curseforge.md`.
- Check before committing: `python3 scripts/store.py --check` (CI runs it: the summary, categories and every store image).
- Publishing is public, so only on Artem's own word: the manually triggered `publish` workflow, steps `draft` (hidden
  Modrinth draft), `submit`, `release`; one file per release jar (the `plan` job reads Java and optional mods from each
  node's `gradle.properties`).
