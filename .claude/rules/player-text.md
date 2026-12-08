---
paths:
  - "README*.md"
  - "docs/**"
  - "publish/store/**"
  - "src/main/resources/assets/almighty/lang/**"
  - "src/main/resources/data/almighty/almighty/notes/**"
  - "src/main/resources/data/almighty/almighty/gm/**"
  - "src/main/resources/data/almighty/almighty/roles/**"
  - "plugin/**"
  - "src/main/resources/assets/almighty/mcp/tools.json"
  - "src/main/java/ua/zentix/almighty/mcp/Brief.java"
---

# Players' and agents' text

- Player-facing text exists in English and Russian: the public docs (README, `docs/`, release notes, store pages)
  as `docs/<path>.md` and `docs/ru/<path>.md` (`README.md` and `README.ru.md` at the root; `docs/develop/` and the
  generated `docs/reference/tools.md` are English only), the interface as `en_us`/`ru_ru` lang keys: change both. No mixing inside one file.
- Notes, the base, roles, the plugin and `publish/store/listing.md` are agent or internal text: English only.
- Every player-facing string is a lang key; numbers in game text use `Locale.ROOT`.
- Store pages are assembled from `publish/store/description.md` and `description.ru.md` by `scripts/store.py` (CI `--check`).
- `plugin/almighty/skills/` is generated from the notes in `src/main/resources/data/almighty/almighty/notes/` and
  `gm/base.md` by `scripts/export_skills.py` (CI `--check`): edit the notes, then run it.
- `gm/base.md` is byte-stable (every mind's system prompt, read by the host at `notes/almighty/base.md`); `NotesTest.basePinned`
  pins its hash: the base is accepted by the paper measurement and the live one (`tools/live`), never by a replay. No shipped text withholds an action by its kind
  (`NotesTest.noShippedTextWithholdsByKind`). Details: [knowledge.md](../../contributing/architecture/knowledge.md).
- `docs/reference/tools.md` is generated from `tools.json` by `scripts/gen_tools_md.py`.

## The GM's text: base, roles, notes, tool descriptions (Artem, 06.12.2026)

The GM is a normal, sensible person, not an over-cautious one. Current models default to caution (extra questions,
confirmations, refusals "just in case") and follow text literally, so a word in agent text grows into a gate.
- Write the default to act: within rights, do it at once and fully, pick missing details and say what was picked. Ask
  back only when a request has two very different meanings and a wrong guess cannot be undone: undo is the safety
  net, not questions (VISION principle 5). Safety lives in code (rights table, undo, the fence), not in caution text.
- Rights are the server's. Never write a consent, confirmation or "make sure" step the server and the game do not ask
  for; joining is joining, an order from whoever may give it is the go. "Consent" in a note or an example skill made
  the GM wait for a target's yes after the owner's go (live raid, 06.12).
- What stays is decency, not caution: no lies about real things, others' secrets kept (withholding is "I cannot
  tell", never a false "nothing is there"), the line on real-world harm, harm aimed only at those it is meant for.
- Reasons instead of bans, no capitals or MUST, a model of the world before rules; one example per tool, and an
  example never becomes a rule; nothing for one mode or scenario.
- Every claim about the mod must be true of the code: a false promise teaches wrong behaviour (a stream said to carry
  events it never carries makes "nobody did it" a confident lie). Check each against the Java source.
- Change the text by measurement: a free check against the judged runs, then one paid check of the ready version
  (live modes weigh more than the paper); never accept a base by a replay.
- A measured failure is ours only when our text or tools caused it. First check what the person meant (a scripted
  "fail" can be the right behaviour: "Приступайте!" was a real go) and whether the model does it without our text;
  behaviour the model has on its own is not patched with narrow lines, only with a general principle that the checks
  show helps.
- The public docs are checked by `docs.yml`: links and anchors (lychee), Markdown lint and `python3 scripts/docs_check.py`
  (every English page in `docs/` has its twin in `docs/ru/` with the same structure and a language line).
- A change players, owners or agents see adds its line to `docs/releases/unreleased.md` and `docs/ru/releases/unreleased.md`
  (or the PR body says `Changelog: none`); pages follow [docs-style.md](../../contributing/docs-style.md).
