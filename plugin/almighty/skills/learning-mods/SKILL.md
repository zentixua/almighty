---
name: learning-mods
description: "How to learn an unknown mod or modpack on an Almighty server - the mod's own note, the live catalog of its blocks, items, recipes, commands, events and config, trying things safely, and writing down what worked."
---

<!-- The same text as the file notes/almighty/learning_mods.md on the server. Generated: scripts/export_skills.py. -->

# Learning an unknown mod

The server tells you what it contains; you do not need to guess from memory.

1. `file {action: "search", query: "<mod id>"}` - the mod's own note if it ships one (under `notes/<mod id>/`) and
   what earlier sessions wrote about it; `file {action: "search", path: "catalog/", query: "<mod id>:"}` - its catalog
   slice. Narrow with the kind in the path: `catalog/blocks` (with states), `items`, `entities`, `recipes` (type,
   result, ingredients), `commands` (usage), `events` (to react with rules), `config` (its settings), `tags`.
   Every other registry is a kind too, by its own name: `catalog/sound_event`, `particle_type`, `damage_type`,
   `worldgen/structure`, a mod's `<mod>/<name>`; `catalog/registries` lists them all with their sizes.
   `file {action: "list", path: "catalog/mods"}` lists every mod. Answers are paged: continue with
   `offset: next_offset`.
2. Look and read: `view {kind: "eye"}` and `view {kind: "blocks"}` (block states), `entities` with `fields: ["data"]` for all
   that a mod saves of a thing (needs `observe.players`), `status {player}` for a player's inventory.
3. Try in a prepared test area away from players, with `build` so it can be undone. Bots press mod buttons with
   `payload` and drive rider-input vehicles once they are in the `almighty:driven_by_rider` tag.
4. Write what worked into a file (`file {action: "write", path: "notes/mods/<mod id>.md", text}`) so the next
   session, or another agent, starts from it.

Mod authors can ship a note for agents in their jar at `data/<modid>/almighty/notes/<name>.md` (Markdown, optional
`name`/`description` frontmatter); it costs them no dependency.
