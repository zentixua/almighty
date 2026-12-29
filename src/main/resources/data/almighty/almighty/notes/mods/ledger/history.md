---
name: history
description: "Who did this" from the server's block log (Ledger, Neo-Ledger) - how to ask, what is logged, what is not, and rolling it back.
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
- What the game master itself built: `own_changes` lists those changes; `build {undo_change: id}` takes one back.
- Edits by tools like WorldEdit, and what some mods' machines move.
- What another mod's own explosions remove may be missing: no rows after such a blast do not mean nothing was lost.

`incomplete`: the logger is still writing, as after a big blast; ask again in a minute before you say what happened.

## Rolling it back

`build {undo_history: {start, end, since, until, by}}` puts back what those rows recorded, at an admin's request. Read
the same box with `view` first and say what will come back; name the player (`by`) unless everything there should go
back. A smaller box and a shorter time are safer than large ones.

- It also takes out what anyone put into containers in that time, and that is gone: one more reason to name the player.
- What changed since stays (`blocks.changed_since`): read that count, and say so when all is not as it was.
- `returned_though_taken_by`: these items are in their containers again, and the thief still has them too. Tell the
  admin who and how many: asking for them back is people's business. Dropped items stay with whoever picked them up.
- It is one change: `build {undo_change: id}` takes it back. `half_done` means it was cut off: undo that change, then
  roll back again.
- Refused because rows there were rolled back before with the logger's own command (`/ledger rollback`): take a box, a
  time or one player without them.
- `blocks.left_out_below_owner`: fire, fluids, explosives and blocks never built for others; the owner's own request
  brings those back.

## Who may ask

A player may ask about their own doings anywhere, and about everything in a box inside their own claim (blocks and
containers); the rest is for admins. A log says what happened, not why: tell a player what is recorded and leave
judging people to them and the owner.
