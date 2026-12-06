---
name: ships
description: Sable ships - where they live, how to read them, and what the bridge refuses there.
---

# Sable ships

Served only while Sable is installed. A Sable ship's blocks live on a plot far away (x from about 20 480 000): the
bridge refuses building, loading areas, spawning bots and teleports at coordinates beyond 20 000 000, because the
plots belong to Sable and a chunk ticket there breaks the server. Work with a ship through its own levers instead:

- `gm.ship(name)` / `gm.ships()` in a `script`: the ship objects (position, rotation, velocity, plot, block
  entities), e.g. `script {code: "gm.ships().collect { [it.name(), it.pos()] }"}`.

A ship is not an entity: `entities` does not list it. Sable velocity is in blocks per second.
