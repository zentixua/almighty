---
name: diagnose
description: "Why a player's game lags or the server is slow - diagnose.profile names the cost by mod with who called whom, frame times, stutters and garbage; diagnose.system tells memory flags, Java, processor and graphics card; try a setting, measure, put it back; what to advise on launch parameters; the same for the server's tick."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/diagnose.md by scripts/export_skills.py; edit the note, not this file. -->

# What makes the game slow

Measure, do not guess: a person's "it lags" may be a mod, a setting, too little memory, the graphics card or the
server. First `status`: a server below 20 `tps` is felt as lag by everybody, whatever their computer.

## A player's client
In a client program (the player needs Almighty's client part):

```
script {"on": "Alex", "code": "return await diagnose.profile(10)"}
script {"on": "Alex", "code": "return diagnose.system()"}
```

A `script` on a client is cut off at 30 seconds: profile up to 20 there, longer from a kept program (below).

`profile(seconds)` (up to 120) records while the person plays, unseen, and answers:
- `laps`: frames, `per_second`, `median_ms`, `p95_ms`, `p99_ms`, `longest_ms`. A good median with a bad p99 is stutter.
- `time`: the render thread's time by mod, in `percent`. The order is right, the size is rough. `chain` says who called
  whom: `slowmod > iris` is slowmod's doing though iris was at work. `minecraft` is the game's own code.
- `native`: the share spent outside Java. Drawing and waiting land there, on whoever made the call: a mod that is
  mostly native draws a lot, which is not a fault. Much of it in a method that shows the finished frame (`flipFrame`,
  `presentFrame`, `present`, `acquireNextTexture`) is waiting for the card or the screen, in `limitDisplayFPS` for the frame
  limit in the settings: then that decides, not a mod.
- `slow`: the frames at least twice as long as usual, their time by mod, and how many held a garbage pause (`with_gc`).
- `garbage`, `garbage_mb_s`: who fills the memory. `memory`: the most the game may use (`max_mb`), what the last
  cleaning left (`after_gc_mb`; a quick cleaning leaves old garbage too, so judge memory by a minute or more), the pauses.
  `cpu`: percent of the whole processor, the game's and everybody's.

The first measurement after joining is worthless (Java is still warming up): wait a minute. The person should play as when
it lags, not stand in a menu.

## Try a setting, measure, put it back
This takes most of a minute, so it is a kept program: write it with `file {action: "write", path: "client/try-distance", text:
{players: ["Alex"], code}}`, read its answer on the stream `client/try-distance`, then remove the file.
Measure before, with the change, and after it again; when before and after differ much, the scene changed and says nothing.

```js
const mc = game.type('net.minecraft.client.Minecraft').getInstance()
const distance = mc.options.renderDistance(), was = distance.get(), fps = {}
try {
  for (const [name, value] of [['before', was], ['with 8', 8], ['after', was]]) {
    distance.set(value)
    await diagnose.profile(5)                  // the world is drawn anew
    fps[name] = (await diagnose.profile(10)).laps
  }
} finally { distance.set(was) }
emit(fps)
```

Leave the better value only when the person asked for it.

## Launch parameters
You cannot change them: say in plain words what to set in the launcher, one thing at a time, and measure again.
- `after_gc_mb` near `max_mb` and many pauses: more memory (`-Xmx`), up to about half of what the computer has. Plenty free
  after cleaning: more memory helps nothing.
- `Graphics card` lists several and the card in use (`Backend API`, from 26.3 `Graphics Device`) is the weak one built
  into the processor: the game runs on the wrong card; the person picks the strong one in the system's graphics settings.
- `JVM Flags` with a long list copied from the internet: try without it.

## The server
The same recorder reads the server's thread, from an owner's script; laps are ticks:

```
script {"code": "ua.zentix.almighty.diagnose.Profile.record('Server thread', 10)"}
```

Many mobs or items show as `minecraft`: `entities` tells where they are.
