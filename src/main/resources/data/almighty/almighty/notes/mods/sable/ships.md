---
name: ships
description: Sable ships - where they live, how to read them, and what the bridge refuses there.
---

# Sable ships

Served only while Sable is installed. A Sable ship's blocks live on a plot far away (x from about 20 480 000): the
bridge refuses building, loading areas, spawning bots and teleports at coordinates beyond 20 000 000, because the
plots belong to Sable and a chunk ticket there breaks the server. Work with a ship through its own levers instead:

- `entities {type: "ship"}` lists them, as any other thing: near a place, or by name (`where: {name: "Drone"}`). Of a ship
  `fields` also has `orientation`, `rotation_deg`, `up`, `angular_velocity`, `box`, `plot` and `pivot`. In a `script`:
  `gm.call('entities', [type: 'ship', fields: ['name', 'pos', 'speed']]).found`.
- The ship objects themselves (`g.ships()`, `g.ship(name)`) only in the owner's code, inside `gm.sync { s, g -> ... }`
  (a rule's `gm` has them too); read facts through `entities` and keep `sync` for changes.

A ship is no entity of the game: commands and selectors do not reach it. Its velocity is in blocks per second.
