---
name: ships
description: Sable ships - where they live, how to read them, and what the bridge refuses there.
---

# Sable ships

Served only while Sable is installed. A Sable ship's blocks live on a plot far away (x from about 20 480 000): the
bridge refuses building, loading areas, spawning bots and teleports at coordinates beyond 20 000 000, because the
plots belong to Sable and a chunk ticket there breaks the server. Work with a ship through its own levers instead:

- `ships` (`name`, or `center` and `radius`): each ship as plain data (`name`, `uuid`, `dimension`, `pos`,
  `orientation`, `rotation_deg`, `up`, `velocity`, `speed`, ...). In a `script`, the same method: `gm.call('ships', [name: 'Drone'])`, e.g.
  `script {code: "gm.call('ships').collect { [it.name, it.pos] }"}`.
- The ship objects themselves (`g.ships()`, `g.ship(name)`) only in the owner's code, inside `gm.sync { s, g -> ... }`
  (a rule's `gm` has them too); read facts through `gm.call('ships')` and keep `sync` for changes.

A ship is not an entity: `entities` does not list it. Sable velocity is in blocks per second.
