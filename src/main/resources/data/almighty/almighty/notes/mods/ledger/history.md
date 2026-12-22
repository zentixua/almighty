---
name: history
description: "Who did this" from the server's block log (Ledger, Neo-Ledger) - how to ask, what is logged, what is not.
---

# Who changed what

Served only while Ledger or its NeoForge port, Neo-Ledger, is installed. `view {kind: "history", start, end, since}`
reads a box from `since` seconds back, newest first; `by` narrows it to a player's name or a cause (`@tnt`, `@creeper`,
`@command`); `page: next` reads on with the same box. For a chest, ask for just its block (both blocks of a double one).

An entry is one act: `who`, `action`, `object`, `count`, and `at` or a box (`from`, `to`). A blast is a few entries, not
hundreds.

- `block-break`, `block-place`, `block-change`: blocks; `was` is the block it replaced.
- `item-remove`, `item-insert`: taken out of or put into a container. The same item inserted elsewhere by the same
  player a moment later is a move, not a theft.
- `item-drop`, `item-pick-up`, `entity-kill` and others about players and mobs.
- `rolled_back`: someone undid it with the logger's own command.

What `who` says:

- A name: that player. `@tnt (Ann)`: TNT that Ann lit. TNT set off by redstone or by another blast may name nobody.
- `@command`: a command block, the console or a data pack. `@broke`: a container's contents, spilled when it was broken:
  look for the `block-break` at that place to see by whom.

What it cannot say:

- Anything from before the logger was installed, or that its owner has purged.
- What the game master itself built: `own_changes` lists those changes; `build {undo: id}` takes one back.
- Edits by tools like WorldEdit, and what some mods' machines move.

A player may ask about their own doings anywhere, and about everything in a box inside their own claim (blocks and
containers); the rest is for admins. A log says what happened, not why: tell a player what is recorded and leave
judging people to them and the owner.
