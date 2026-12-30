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

`profile(seconds)` (up to 120) records while the person plays, unseen, and answers:
- `laps`: frames, `per_second`, `median_ms`, `p95_ms`, `p99_ms`, `longest_ms`. A good median with a bad p99 is stutter.
- `time`: the render thread's time by mod, in `percent`. The order is right, the size is rough. `chain` says who called
  whom: `slowmod > iris` is slowmod's doing though iris was at work. `minecraft` is the game's own code.
- `native`: the share spent outside Java. Drawing and waiting land there, on whoever made the call: a mod that is
  mostly native draws a lot, which is not a fault. Much of it in `flipFrame` or `updateDisplay` is waiting for the card, the
  screen or the frame limit: then the card or the limit decides, not a mod.
- `slow`: the frames at least twice as long as usual, their time by mod, and how many held a garbage pause (`with_gc`).
- `garbage`, `garbage_mb_s`: who fills the memory. `memory`: the most the game may use (`max_mb`), what is left after
  cleaning (`after_gc_mb`), the pauses. `cpu`: percent of the whole processor, the game's and everybody's.

The first measurement after joining is worthless (Java is still warming up): wait a minute. The person should play as when
it lags, not stand in a menu.

## Try a setting, measure, put it back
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
return fps
```

Leave the better value only when the person asked for it.

## Launch parameters
You cannot change them: say in plain words what to set in the launcher, one thing at a time, and measure again.
- `after_gc_mb` near `max_mb` and many pauses: more memory (`-Xmx`), up to about half of what the computer has. Plenty free
  after cleaning: more memory helps nothing.
- `Graphics card` lists several and `Backend API` names the weak one built into the processor: the game runs on the wrong
  card; the person picks the strong one in the system's graphics settings.
- `JVM Flags` with a long list copied from the internet: try without it.

## The server
The same recorder reads the server's thread, from an owner's script; laps are ticks:

```
script {"code": "ua.zentix.almighty.diagnose.Profile.record('Server thread', 10)"}
```

Many mobs or items show as `minecraft`, with their class among the `methods`: `entities` tells where they are.
