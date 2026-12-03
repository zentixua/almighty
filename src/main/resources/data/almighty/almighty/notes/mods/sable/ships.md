---
name: ships
description: Sable ships - where they live, how to read them, and what the bridge refuses there.
---

# Sable ships

Served only while Sable is installed. A Sable ship's blocks live on a plot far away (x from about 20 480 000): the
bridge refuses building, loading areas, spawning bots and teleports at coordinates beyond 20 000 000, because the
plots belong to Sable and a chunk ticket there breaks the server. Work with a ship through its own levers instead:

- `call {method: "ships", params: {name?, center?, radius?}}`: position, rotation, velocity and plot of each ship;
- `gm.ship(name)` / `gm.ships()` in a script: the ship objects (position, rotation, velocity, plot, block entities).

A ship is not an entity: `entities` does not list it. Sable velocity is in blocks per second.
