# Datapacks, resource packs and restarts

English · [Русский](../ru/features/packs.md)

The game master can change the server as a whole: write its own datapacks, reload data without freezing the game, send
resource packs to players, and restart the server with a countdown.

## What it can do

### Datapacks

The game master writes a datapack as one file of the world's store, so every version is kept and a change can be undone.
It holds functions, recipes, loot tables, advancements, predicates, item modifiers and tags, which vanilla reloads while
the server runs, and, when you ask for it, start-up data such as world generation, dimension types and enchantments:
that is the `code` kind, yours alone, and it may act only from the next start of an enabled pack (on 1.21.1 tags of
those registries reload at once). A start such a pack breaks stops with the game's own message: remove
`<world>/datapacks/almighty-<name>/` and start again; Almighty writes the folder back from its file and leaves the pack
disabled. Undo takes the pack away, not what the world saved while it was active (chunks of an added biome, an added
dimension's region files). Almighty's own data and anything outside `data/` are refused. The pack is written to
`<world>/datapacks/almighty-<name>/` and stays disabled until it is enabled with `datapack enable
"file/almighty-<name>"`.

What a pack's functions do runs on the tick, outside any recorded change, so no undo takes it back. Below the owner, a
pack whose functions change anything waits for the owner's yes. Undoing the change that wrote a pack removes the pack
(or puts its earlier version back), and [`/almighty stop`](../reference/commands.md#almighty-stop) disables every game
master pack. [`/almighty check pack <name>`](../reference/commands.md#almighty-check) shows what a pack defines.

### Reload

Vanilla's `reload` and `datapack enable|disable` hold the server for the whole reload, seconds on a modpack. Sent by the
game master as a command of its own, they run off the tick instead: the game waits only for the steps vanilla must do on
it. Reloads run one at a time, and several asked together share one. Rules keep working across a reload. Inside a
function or behind `execute`, these commands are refused.

### Resource packs

The game master can put a resource pack on every player or on named ones, optional or required, with its own prompt. A
player may decline an optional pack; declining a required one disconnects them. A player who joins later gets every pack
that is on for them; bots get none. Undoing the change takes the pack off again.

It can also draw a pack itself. With a pack for the look and the sound, and a [rule](scripts-and-rules.md) for what the
thing does, it makes items such as a sword that calls lightning: no mod, no command from you. The pack holds pictures,
models and sounds that players' games already know how to show, so nothing needs installing. A player who declines it
still holds a working item, without its own look and sound. When a pack has a mistake that players' games would hide in
their logs, such as a broken picture or a missing file, the game master is told at once.

On a dedicated server, players download packs from the game port itself: the server answers HTTP there and gives each
player the address they joined with, so you open no other port. Where players cannot reach the game port over HTTP
(behind Velocity or BungeeCord, a Minecraft-only tunnel, a CDN), set `packs.public_url` to a place that serves
`<world>/almighty/packs/<sha1>.zip`. With `packs.host = false` and no public URL, packs are not sent.

### Restart

Ask the game master to restart the server, and it runs vanilla's `stop` through a countdown in chat. Every player sees
"The server restarts in \<n> s." (or "The server stops in \<n> s." when no supervisor starts it again), then the server
saves and stops as with `stop`. With `restart.supervised = true` it exits with `restart.exit_code`, so your start
script, systemd unit, Docker restart policy or panel starts it again; otherwise it stays down, and the game master tells
you so. `/almighty stop` calls off a countdown that is still running ("The server stop is called off.").

> [!NOTE]
> A restart works only on a dedicated server, one at a time. `stop` anywhere else (in a function, behind `execute`,
> beside other commands, in a script, a rule or a bot's chat) is refused for every agent.

## Who may use it

| Node or kind | Default | Allows |
|---|---|---|
| [`almighty.packs`](../reference/permission-nodes.md) | admin | Put resource packs on players (a player may decline an optional one) |
| [`almighty.packs.required`](../reference/permission-nodes.md) | owner | Put required resource packs on players |
| [`almighty.packs.write`](../reference/permission-nodes.md) | owner | Write the game master's datapacks (their functions run on the server at level 2) |
| `server.admin` | admin | Reload data and enable or disable datapacks (an effect kind; admins hold it in every shipped profile) |
| `server.restart` | owner | Restart or stop the server (an effect kind) |

How effect kinds and profiles decide: [Rights by effect](../admin/permissions.md#rights-by-effect-world-profiles).

## How to use it

- "Make a datapack that adds a recipe for saddles from leather."
- "Reload the datapacks."
- "Give everyone the medieval resource pack, optional."
- "Make me a lightning sword."
- "Restart the server."

## Settings

In `config/almighty-common.toml` ([Configuration](../reference/configuration.md#configalmighty-commontoml)):

| Key | Default | Meaning |
|---|---|---|
| `packs.host` | `true` | Serve resource packs on the game port of a dedicated server (applies on restart) |
| `packs.public_url` | `""` | Base URL players download packs from when they cannot reach the game port over HTTP |
| `restart.supervised` | `false` | Whether something starts the server again after it stops |
| `restart.exit_code` | `75` | The exit code of a supervised stop |
| `restart.countdown_seconds` | `10` | Seconds of countdown in chat before the server stops |

All but `restart.countdown_seconds` are the machine's own keys: they change only by hand, never by asking the game
master.

## Limits

- A datapack: at most 512 files and 1 MB of text.
- A resource pack: at most 250 MB.
- Pack downloads from the game port: 32 at once per address, 1,024 in all; a download with no progress for 30 seconds is
  closed.

See also: [Configuration](../reference/configuration.md) · [Safety and security](../admin/safety.md) ·
[Hosting](../admin/hosting.md) · [Scripts and rules](scripts-and-rules.md)
