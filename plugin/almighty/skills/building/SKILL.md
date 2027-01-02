---
name: building
description: "Building in the world with Almighty - build ops (fill, set, layers, save, template), saving a place and putting it back, undo, loading distant places and reading blocks back."
---

<!-- The same text as the file notes/almighty/building.md on the server. Generated: scripts/export_skills.py. -->

# Building

- Ops run in order. Of `layers`: bottom to top, rows north to south, characters west to east; a symbol not in the palette leaves the
  block as it is; layers alike are written once, `{"rows": ["#.#", "..."], "times": 5}` is a wall 5 high.
- A picture on a wall or a floor, for every player: maps in frames (`every_client`, "A picture").
- The answer holds the job id and its `change`. When a build ends and no call of yours was waiting for it, a note tells
  you, so go on with other things meanwhile. Writes drop almost no items (a torch on a removed wall just goes; rails and redstone may
  still pop off); undo takes away the entities a template laid, and brings none back.
- Save a place before it is fought over, blown up or rebuilt; `template` then puts it back in seconds, whatever changed it
  (explosions, players, mods), as one change that undo takes back. The save's answer has the `origin` to use.
  - A template is vanilla's file (`/place template` and structure blocks read it too) and stays until the owner deletes
    it; a name is used once, so save again under a new one. It must be saved in a call before the one that lays it down.
  - `"entities": true` on `save` keeps the item frames, paintings, armor stands and mobs in the box, never players, and on
    `template` lays them down (`entities`; `entities_standing`: one stands there already), as summons,
    each and its items counted (a standing one too): below the owner one a summon may not bring refuses the build. Without it `entities_left_out` counts them. Tell your player.
  - Chests, signs and the like come back with their contents. For a player below the owner they come back without
    (`data_left_out`), or their items would be made twice; those still standing are left as they are.
  - `template` lays down datapacks' and mods' structures too. `"mirror": "front_back"|"left_right"` and then `"rotation":
    "clockwise_90"|"180"|"counterclockwise_90"` turn it as `/place template` does, doors and stairs with it; `origin` is
    the lowest corner of what then stands. Half an arena saved, then its other half to the east, mirrored; and the same place turned elsewhere:
```
build {"ops": [{"op": "save", "from": [0, 64, 0], "to": [3, 66, 5], "template": "arena_west"}]}
build {"ops": [{"op": "template", "origin": [4, 64, 0], "template": "arena_west", "mirror": "front_back"}]}
build {"ops": [{"op": "template", "origin": [0, 64, 8], "template": "arena_west", "rotation": "clockwise_90"}]}
```
- A village or another structure of the game's: `command` with `place structure <id>`, or `place jigsaw <pool> <target> <depth>` at any depth.
  Its pieces are found off the tick and put down over the next ticks: usually 1 to 5 s, a jigsaw of depth 20 up to a minute or more. The answer
  has `pieces`, `from` and `to` once it stands (a long one answers with the job's id first), and the lines after it wait for it. In a rule or `gm.sync` the answer is
  the job's id at once, and what follows runs before it stands. Undo does not take it away: `save` the place before.
  - A village with its houses is `place structure minecraft:village_plains` (or `_desert`, `_savanna`, `_snowy`, `_taiga`). `place jigsaw` of a village
    pool lays only its roads, lamps and trees, however deep: the game leaves no room for houses there.
  - `place structure` needs its whole area loaded (`area {action: "prepare"}`), `place jigsaw` only its start.
  - `place feature`, `place template`, and a `fill` or `clone` of 32,768 blocks run whole in one tick, the last two up to half a second; `build` does not hold the server.
- To look at or read a place where no player is, first
  `area {action: "prepare", from: [x,z], to: [x,z], wait: 30}`; release it when done. One nobody has looked at or
  worked in for 5 minutes may give its chunks to other work that finds too few left: a note tells you, prepare it again.
- Check your work: `view {kind: "blocks", from, to}` returns the blocks as text in the same layer format as
  `build`, `times` included (fed back into `build`, `.` and `?` are not in the palette and leave blocks as they are: map
  air to `air` in the palette to clear); `look` and `map` return pictures.
- Know the ground first: `view {kind: "map", center, size, image: false}` answers heights and top blocks as numbers. What is missing or
  changed: `view {kind: "blocks", from, to, with: {from: [x, y, z]}}`, or `with: {template: "name"}` (no to), lists only the differences.
  `contents: true` on `view {kind: "blocks"}` adds what chests and signs hold.
- What stands in a large place, and where: `view {kind: "blocks"}` with `find: ["fire", "#minecraft:logs", "oak_door[open=true]"]`, up to 1,024
  blocks each way, the first 64 places of each. A box too large for text, without `find`, is counted by block.
- What players built is theirs: the house norms decide whether you build over it; when nothing says otherwise, pick
  empty land or the area the owner gave you.
- Another request's block work holds its box while it runs and a minute after: `busy` (409) says in `holder` whose request, what, where and
  `free_in_seconds`. Tell your player, then pick another place or ask again when it is free.
  Your own work never blocks you; another mind's does, also when it works for the same player. Only the owner's own request may pass `override: true`.
