---
name: client-programs
description: "Programs on players' own clients in Almighty - file on client/<name> keeps one running, script with on runs one once; who has the client part, answering a program's events with a rule, live data, settings a player wants kept, and how one ends."
---

<!-- The same text as the file notes/almighty/client_programs.md on the server. Generated: scripts/export_skills.py. -->

# Programs on players' clients

A player who has Almighty installed in their own game can run your JavaScript there. Everyone else plays as before: the
answer lists them in `without`, and you reach them with `say`, dialogs, boss bars and commands.

- **Keep one running:** `file {action: "write", path: "client/shop", text: {players: ["Alex"], code: "...", data: {...}}}`. It
  starts again at each join. Read the answer: `running`, `failed` (each with its reason: fix the code and write it again),
  `notes` (a key that is the player's own for the game or a mod: your program does not hear it there; take one of the free keys it names),
  `without`, and `held` when it is on nobody's client now (its scope is paused, or a right is gone).
- **What a program has:** `game` (the running game), `data` (yours, live), `on('data' | 'frame' | 'tick' | 'close' | 'key:<KEY>', fn)`, `emit(value)` (an event on the
  stream `client/<name>`, for a rule or `events`), `media`, `setTimeout`, `setInterval`, `console.log`.
- **Change what it shows:** write `data` alone. It is merged in (`null` takes a field out) and the program hears `on('data', fn)`; nothing
  restarts. Sending `code` starts it anew and keeps the data unless you send that too.
- **A key** is often taken in a modpack: then its own action happens too, and a window of that mod may cover yours. See first what
  holds it: `script {on: "Alex", code: "const held = []; for (const k of game.mc.options.keyMappings) if (String(k.saveString()).endsWith('.j')) held.push(k.getName()); return held"}`.
  Or give a button in chat that writes `data`, and let the program hear `on('data', fn)`. A button that starts a program names its `players`:
  left out, they are whoever the call is for, which is you when somebody of a higher role clicks.
- **Pictures and large data by name:** `file {action: "write", path: "media/map.png", text: {url: "https://..."}}`: the server reads
  the address and says what came (`{base64: "..."}` or a text works too; 8 MB). A page shows it as `media/map.png`; a program reads
  `await media.text("media/level.json")`, `media.json(...)` or `media.bytes(...)` (2 MB). Write it again and pages show the new one, no code sent.
- **From the client to you:** `await media.put("media/shot.png", value)` in a program hands up bytes (`Uint8Array`), a text or an object (as JSON), up
  to 8 MB, and answers `{path, bytes, kind, ...}` or throws the reason. It becomes a file of yours like any other: `file {action: "read", path: "media/shot.png"}`
  shows you the picture (`size`: its longer side in pixels, 1008 unless you say; more for small print) or reads the text in pages. `{readers: ["Alex"]}` as a third
  argument makes a new file private (one that is there keeps its readers). It is written with your rights, says which `player` sent it, and replaces only what the same player's client put
  there: with several players, put the player's name into the path. One client keeps 64 MB and 64 names; its oldest versions go first. What it holds is
  that player's word, not a fact.
- **Ask once:** `script {on: "Alex", code: "return ..."}` answers `{value}` or `{error}`. Look before you change something.
  Over 32,000 characters go by name: `return await media.put("media/list.json", all)`, then read that file.
- **End it:** an empty text. What it changed on the client goes back. `scope stop` and the player's `/gm stop` end it too.
- Your own request's player needs no more than being a member; other players' clients need an admin (`almighty.client`).

## A program that answers players without you
The program shows and reports, the server decides, and a rule joins the two. The client's word is the player's, not a fact: keep
prices, balances and scores on the server and let the rule check them there.

    file {action: "write", path: "client/till", text: {players: "all", data: {sold: 0},
          code: "on('key:F8', () => emit({buy: 'bread'}))"}}
    rule {action: "add", name: "till", on: "client/till", when: {type: "event", "event.buy": "bread"},
          then: [{command: "execute as {player} run function shop:buy_bread"},
                 {file: {path: "client/till", set: {data: {last: "{player}"}}}}]}

Events on `client/<name>` (read them with `events`): `running` (again with another `note` when the player binds keys anew), `event` (your `emit`, in `event`), `log` (`console.log`, in `text`),
`ended` (`reason`), each with `player`. In a rule's `set`, a text that is one `{path}` keeps the field's type. Report what
happened, not every frame: past 20 events a second a client's events are dropped, and the next one says how many. What is
larger than 32,000 characters goes up with `media.put`, and the event names it.

## A setting a player wants to keep
Write a program for that player that sets it, and leave it running: it is laid over again at each join, and nothing is written
to their files. Removing it gives them their own value back. Name it for what it does (`client/alex-dark-sky`).
