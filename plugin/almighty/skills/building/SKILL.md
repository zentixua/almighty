---
name: building
description: "Building in the world with Almighty - build ops (fill, set, layers, save, template), saving a place and putting it back, undo, loading distant places and reading blocks back."
---

<!-- The same text as the file notes/almighty/building.md on the server. Generated: scripts/export_skills.py. -->

# Building

- `build {ops}` runs in portions between ticks, so the server keeps running, and records an undo snapshot.
  Ops, applied in order:
  - `{"op": "fill", "from": [x,y,z], "to": [x,y,z], "block": "stone", "mode": "replace|keep|hollow|outline"}`
  - `{"op": "set", "pos": [x,y,z], "block": "oak_stairs[facing=east]"}`
  - `{"op": "layers", "origin": [x,y,z], "palette": {"#": "stone", "D": "oak_door[half=lower]"}, "layers": [["#.#", "..."], ...]}`:
    layers bottom to top, rows north to south, characters west to east; a symbol not in the palette leaves the
    block as it is. Layers alike are written once: `{"rows": ["#.#", "..."], "times": 5}` is a wall 5 high.
  - `{"op": "save", "from": [x,y,z], "to": [x,y,z], "template": "arena"}`: reads the box into a new structure template
    and writes nothing in the world.
  - `{"op": "template", "origin": [x,y,z], "template": "arena"}`: lays a template down, its lowest corner at `origin`,
    writing only the blocks that differ.
- A picture on a wall or a floor, for every player: maps in frames (`every_client`, "A picture").
- Blocks are written as in `/setblock` (`minecraft:` optional, states in brackets).
- The answer holds the job id and its `change`. When a build ends and no call of yours was waiting for it, a note tells
  you, so go on with other things meanwhile. `build {undo_change: change}` restores its blocks and block entity contents where
  nobody changed them since. Writes drop almost no items (a torch on a removed wall just goes; rails and redstone may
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
    the lowest corner of what then stands. The other half of a symmetrical arena is the first half saved and mirrored.
- A build waits for its chunks by itself. To look at or read a place where no player is, first
  `area {action: "prepare", from: [x,z], to: [x,z], wait: 30}`; release it when done. One nobody has looked at or
  worked in for 5 minutes may give its chunks to other work that finds too few left: a note tells you, prepare it again.
- Check your work: `view {kind: "blocks", from, to}` returns the blocks as text in the same layer format as
  `build`, `times` included (fed back into `build`, `.` and `?` are not in the palette and leave blocks as they are: map
  air to `air` in the palette to clear); `view {kind: "look", from, to, direction: "north"}` and `view {kind: "map", center, size}` return pictures.
- Know the ground first: `view {kind: "map", center, size, image: false}` answers heights and top blocks as numbers. What is missing or
  changed: `view {kind: "blocks", from, to, with: {from: [x, y, z]}}`, or `with: {template: "name"}` (no to), lists only the differences.
  `contents: true` on `view {kind: "blocks"}` adds what chests and signs hold.
- What stands in a large place, and where: `view {kind: "blocks", from, to, find: ["fire", "#minecraft:logs",
  "oak_door[open=true]"]}` counts those blocks in up to 1,024 blocks each way and lists the first 64 places of each, in
  one call and without a script. A box too large for text, without `find`, is counted by block.
- A whole structure goes in one `build`, within the limits the owner set (a refusal names the one it met): the server
  lays it over as many ticks as it needs, and one undo takes it back. A part you have finished may go at once, while you still think out the rest.
- `/fill` and `/clone` in `command` are for small changes; anything large belongs in `build`.
- What players built is theirs: the house norms decide whether you build over it; when nothing says otherwise, pick
  empty land or the area the owner gave you.
- Several players' requests run at once: another request's block work holds its box while it runs and a minute
  after. A build or fill there answers `busy` (409) with `holder` (whose request, what, where, `free_in_seconds`)
  and writes nothing: tell your player whose work is there, then pick another place or ask again when it is free.
  Your own work never blocks you; another mind's does, also when it works for the same player. Only the owner's own request may pass `override: true`.
