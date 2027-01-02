# Programs on players' clients

English · [Русский](../ru/features/client-programs.md)

The game master can run small programs inside a player's own game: a window, a panel on the screen, a changed
setting, a search for what makes the game lag. It needs the optional client part, which is the same Almighty jar in
the player's `mods/`. This page is for the server owner and for players.

## What it can do

- **Show interfaces:** windows with buttons and text fields, panels over the game, boards standing in the world. They
  can hold items, charts and drag and drop, and change while they are open.
- **Show pictures and use large data by name:** the game master names a picture's address on the web, the server
  fetches it and keeps it with the world, and windows and panels show it, moving pictures (GIF) too. When the game
  master replaces it, everyone sees the new one. Data such as a level or a long table works the same way.
- **Play sound:** music and effects from files the game master names the same way, and tones a program computes. The
  player's own game plays them, at its master volume.
- **Hand files up to the server:** a picture, a recording or a long table that a program has in the player's game goes to
  the server under a name, and the game master looks at the picture or reads the text. It is kept with the world like the
  game master's other files, with a history and [undo](building.md#what-undo-puts-back-and-what-it-cannot).
- **Work with the running game:** read and change what the player's game and its mods hold, their settings included,
  press keys and click in windows. Change how the game itself behaves on that client, for as long as the program runs:
  how high the player jumps, what a screen does.
- **Find out why a game lags:** which mod takes the time, stutters, memory, the computer's hardware and Java. It can try
  a setting and measure again.
- **Answer without delay:** a [rule](scripts-and-rules.md#rules) on the server reacts to a click in a program, so a shop
  works while the game master is busy. Prices and balances stay on the server, because a player can make their own
  client say anything.

A program either runs once, for at most 30 seconds, or is kept: a kept one starts again each time the player joins,
also after a restart of the server, until somebody removes it.

## What it cannot do

A program reaches the game, never the computer:

- no files, except reading the game's own mods, resource packs, shader packs and assets;
- no other programs, no network (pictures and data come from your server), no clipboard, no microphone;
- not the player's account token, and it cannot join another server;
- no chat and no server commands in the player's name, and nothing with their operator's rights. Pressing Enter in a window
  where a program put the words does not send them either, and a line above the hotbar says so.

The settings and values a program writes itself go back when it ends, and the player's `options.txt` keeps their own
meanwhile. What it did by clicking in windows or calling the game's functions can stay. To keep
a setting, the game master keeps the program that sets it.

A program can read what is on that client: the chat window with private messages, and what the player types, commands
and a login mod's password included ([who may send one](#who-may-use-it), [how to switch them off](#stop-a-program)).
The limits above are enforced inside the game, by checks that were attacked and tested but are no proof against every
trick. Players who do not trust a server switch programs off.

## Without the client part

Nothing changes for players without the jar: they join and play as before. The game master is told who has no client
part and reaches them with what every Minecraft client shows: chat, titles, boss bars, chest windows, dialogs (26.x) and
resource packs. A layout of its own, extra keys, settings and lag measurements are not possible there.

## How to use it

Ask in your own words:

- "Show everyone a panel with the arena's score and update it as teams win."
- "Alex's game stutters. Find out which mod does it."
- "Open a shop when a player presses F8: bread for 4 gold, and take the gold on the server."

A player can ask for their own game: "my game lags, try a shorter render distance and tell me if it helps".

## Stop a program

Nobody is asked before a program starts. While a kept one runs, the player's pause menu has the button
**Programs: \<number>** in the top left corner. It opens the list:

- **Stop: \<name>** ends that program until the player joins again or it is started anew, also after a pause. To be rid
  of it for good, ask the game master to remove it if it was made at your request, otherwise ask an admin.
- **Programs from servers** ends all of them and lets no server run any, until the player turns it on again. With no
  program running the pause menu has no button, so turn it on in the mod list's settings screen (NeoForge) or in the
  file (on Fabric with the game closed: it is read as the game starts); the programs come back at the next join at the
  latest. It is `programs.from_servers` in the player's own
  [`config/almighty-client.toml`](../reference/configuration.md#configalmighty-clienttoml).

Esc always closes a program's window. Held for 3 seconds, it ends every program that changes how the game itself
works. [`/gm stop`](../reference/commands.md#gm-stop) ends the kept programs made at your request, on whoever's client
they run (one that runs once ends by itself within 30 seconds); one that somebody else asked for stays.

## Who may use it

| Right | Default role | Allows |
|---|---|---|
| `almighty.client.self` | member | Programs on the client of the player who asks |
| `almighty.client` | admin | Programs on other players' clients |

When someone loses the right, the programs kept at their request stop within a second or two, and go on when they get it
back. How to change a role: [Permission nodes](../reference/permission-nodes.md).

## Settings

| Key | Default | Meaning |
|---|---|---|
| [`clients.enabled`](../reference/configuration.md#configalmighty-commontoml) | `true` | Whether programs run on players' clients at all. |

To switch them all off, write this in `config/almighty-common.toml`. No restart is needed:

```toml
[clients]
enabled = false
```

Kept programs end on every client within a few seconds, one that runs once within 30 seconds, and none starts. They stay
saved and run again when you switch it back on.

## Limits

- On one client run up to 6 programs that the player asked for themself and 6 others. The server keeps 256 of each kind.
- A program's code and its data are at most 256 KB each, and it has 32 MB of memory of its own.
- Pages show PNG, JPEG, WebP, GIF, BMP and SVG pictures of up to 8 million pixels, such as 3840 × 2160. The game
  master is told which picture a player does not see and why.
- One program shows up to 64 pages at once, such as a window over a panel or several boards in the world. What they hold
  is counted together.
- Sound files are Ogg Vorbis, MP3 or WAV. A program plays up to 32 sounds at once, about seven of them longer than ten
  seconds.
- A picture, a sound or a data file is at most 8 MB, all of them with their earlier versions 512 MB. The server reads only
  public `https` addresses, for someone with the right [`almighty.web`](../reference/permission-nodes.md) (members by
  default). A client gets a file only while a program runs there, asks nobody but your server for it and writes
  nothing to disk. A file that is limited to some readers goes to nobody else.
- What programs hand up from one player's client takes at most 64 files and 64 MB of that, from all players 256 MB; the
  oldest earlier versions make room by themselves. Such a file never replaces one of the
  game master's own or another player's.
- All programs together get at most a fifth of each frame's time, 1 to 10 ms. One that computes for longer than 2
  seconds without a pause is ended.
- What the game itself waits for counts apart: a program's answer to a game event may hold it for up to 2 seconds at
  once, a page's layout for 1 second, and each for a quarter of the time in the long run. A program past that is ended.
- A key that the player's game or another mod already uses stays the player's: a program does not hear it, and the game
  master is told whose it is and which keys near it are free.
- A program's window that shows nothing for 2 seconds closes by itself, so the player is not stuck in it. While the
  program still computes or its pictures load, it has 10 seconds.
- One client sends the server at most 20 program events a second; more are dropped and counted.
- [Undo](building.md#what-undo-puts-back-and-what-it-cannot) covers kept programs. What a program did that ran once is
  not undone.

See also: [Permission nodes](../reference/permission-nodes.md) · [Privacy](../admin/privacy.md) ·
[Scripts and rules](scripts-and-rules.md) · [For players](../players/README.md)
