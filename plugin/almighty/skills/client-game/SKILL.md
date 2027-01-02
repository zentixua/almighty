---
name: client-game
description: "What a client program (file client/<name>, script {on}) can do with the running game through `game` - any class, field and method by name, events, settings, screens and keys of a player's own client."
---

<!-- The same text as the file notes/almighty/client_game.md on the server. Generated: scripts/export_skills.py. -->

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
  the function: keep it short.
- **In any method**, where there is no event: `game.hook(where, 'method', before, after)`. `where` is a class, or an object for its calls alone;
  of several with one name say `'add(double, double, double)'` as `game.look` writes it. `before(self, ...args)` gives nothing, a list of new
  arguments, or `{result: value}` to leave the method out; `after(result, self, ...args)` nothing or `{result: value}`. `{result: value}` in place of
  a function answers without asking: for a method called thousands of times a frame. A subclass with a method of its own is hooked by itself.
  Your own calls go past hooks. No constructor, nothing that leads out of the game, and what you give must fit, else your program ends.
  `const off = game.hook(...)`, `off()` takes it away; with the program all go.
  ```js
  const solid = game('net.minecraft.world.phys.shapes.Shapes').box(0, 0, 0, 1, 0.9, 1)                         // walks on water and lava
  game.hook(game('net.minecraft.world.level.block.LiquidBlock'), 'getCollisionShape', {result: solid})
  game.hook(mc.player, 'turn(double, double)', (self, x, y) => [-x, -y])                                       // a mirrored mouse
  const seen = {}                                                                                            // which particles come most; past 200 of a kind, none
  game.hook(mc.particleEngine, 'add(Particle)', (self, p) => { const kind = String(p).split(',')[0]; if ((seen[kind] = (seen[kind] ?? 0) + 1) > 200) return {result: null} })
  ```
  An event, a field or a setting that does the same is cheaper: each call of a hooked method waits for your function.
- **A class of your own**: `const Mine = game.extend(game('net.minecraft.client.gui.screens.Screen'), {init(self) { self.super$init(); }, tick(self) { ... }})`,
  then `new Mine(...)` with the parent's constructors. An abstract method needs a function; `self.super$name(...)` is the parent's.
- **Final fields** of an object are written like others and come back; not a record's or a class' own (`static final`): put a new object where the old one stands.
- **Other threads** of the game (network, sound, chunks): a function without an answer is called a moment later on the client's; one with an answer is
  waited for, a second at most, and a hook there only hears. In a single-player world only the client's thread asks. The log says what was left out.
- **Java's computing**: `java.util.zip` streams, `java.io.ByteArrayOutputStream`, `java.security.MessageDigest`, `java.util.concurrent.CompletableFuture` (`then...`, not `join`).
- **Settings**: `game.settings('fov')` lists the game's names, `game.settings('create/')` those of one mod, `game.setting('fov')` reads, `game.setting('fov', 0.5)` writes. The game's by their
  names in options.txt, NeoForge mods' as `modid/file/path.to.value`. They hold while the program runs, and the player's file is
  never touched: to keep one, keep the program. One that takes effect at a restart is refused.
- **Any screen**: `game.widgets()` (text, value, place), `game.click('Done')` or `game.click(x, y)`, `game.type('text')`,
  `game.press('enter')`; `await game.words()` is the text drawn, for mods that draw their own. In the world
  `game.press('key.inventory')` presses a key binding, `game.press('key.sneak', true)` holds it.
- **Pictures and other bulk data** as `Uint8Array`: `game.bytes(image)` (RGBA by rows; `game.bytes(image, x, y, width, height)` a part), of an array of numbers or a
  stream too; `game.paint(image, bytes[, x, y, width, height])` writes; `await game.png(image[, side])` is a PNG file without
  transparency, its longer side at most `side` pixels (1008). A typed array fits where Java takes an array of the same kind (a `Float32Array` for a `float[]`).
  A full HD frame costs a program up to half a second of computing each way, more on a slow machine, and a turn of over 2 s ends it: `await` a timer between two, or read a part.
  `const shot = await game.shot()` is the last frame, on every version; `game.close(shot)` after use.
  An own texture: `const T = new (game('net.minecraft.client.renderer.texture.DynamicTexture'))(16, 16, true)` on 1.21.1, `game.paint(T.getPixels(), bytes)`, `T.upload()`.
- **See what the player sees**: `script {on: "Name", code}` with the lines below, then `file {action: "read", path: "media/shot.png"}` shows you the picture.
  ```js
  const shot = await game.shot();
  try { return await media.put('media/shot.png', await game.png(shot)); } finally { game.close(shot); }
  ```
- **What the game draws into** other mods copy by its format: giving the game's targets another depth (`enableStencil()` on `mc.getMainRenderTarget()`, 1.21.1) spoils
  their pictures and the Fabulous graphics until the window is resized. A target of your own (`TextureTarget`) may have any.
- **Commands of client mods**: `game.command('name args')`.
- **At its end** all fields and settings a program wrote come back. What it did by calls does not: `game.atEnd(object, 'method', ...args)`
  leaves a call for the end.
- An error names the reason. `refused to a program` means the computer lies behind that call: look for another way inside the game.
