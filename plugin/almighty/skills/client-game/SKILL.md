---
name: client-game
description: "What a client program (file client/<name>, script {on}) can do with the running game through `game` - any class, field and method by name, events, settings, screens and keys of a player's own client."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/client_game.md by scripts/export_skills.py; edit the note, not this file. -->

# The player's running game, from a program

`game` in a client program reaches any object of the player's client by its Java name, mods included. Only the game, never the
computer: files, network, other programs, the account's token, chat and commands in the player's name are refused.

```js
const mc = game.mc;                                   // Minecraft.getInstance()
mc.player.getHealth(); mc.fps;                        // methods and fields, private ones too
const V = game('net.minecraft.world.phys.Vec3'); new V(1, 2, 3).x;
for (const e of mc.level.entitiesForRendering()) ...  // lists; maps give [key, value]
game.look(mc.player);                                 // what an object or a class has: start here with an unknown mod
game.read(mc.player, 'getX()', 'getInventory().selected');         // several values in one go
game.table(mc.level.entitiesForRendering(), 'getId()', 'getX()');  // the same of every element; much faster than a loop
```

- **Names** are those of the player's version: 1.21.1 `mc.screen`, 26.3 and later `mc.gui.screen()`. `game.screen` and
  `game.show(screen)` work on all. An enum is taken by its name (`'UP'`), an interface by a function, or by an object of functions.
- **Events**: `game.on('net.neoforged.neoforge.client.event.ClientTickEvent$Post', e => ...)`; on Fabric
  `game.on(game('net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents').END_CLIENT_TICK, mc => ...)`. The game waits for
  the function: keep it short. It hears the client's thread only.
- **Settings**: `game.settings('fov')` lists the game's names, `game.settings('create/')` those of one mod, `game.setting('fov')` reads, `game.setting('fov', 0.5)` writes. The game's by their
  names in options.txt, NeoForge mods' as `modid/file/path.to.value`. They hold while the program runs, and the player's file is
  never touched: to keep one, keep the program. One that takes effect at a restart is refused.
- **Any screen**: `game.widgets()` (text, value, place), `game.click('Done')` or `game.click(x, y)`, `game.type('text')`,
  `game.press('enter')`; `await game.words()` is the text drawn, for mods that draw their own. In the world
  `game.press('key.inventory')` presses a key binding, `game.press('key.sneak', true)` holds it.
- **Closed**: the chat window, what the player types and typed there, password fields and key events meanwhile: passwords go there. To send words or a command, use
  the server's tools.
- **Commands of client mods**: `game.command('name args')`.
- **At its end** all fields and settings a program wrote come back. What it did by calls does not: `game.atEnd(object, 'method', ...args)`
  leaves a call for the end.
- An error names the reason. `refused to a program` means the computer lies behind that call: look for another way inside the game.
