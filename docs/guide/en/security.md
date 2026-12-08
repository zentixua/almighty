# Safety and security


## What the AI is

- Almighty contains no AI model and calls no AI service. The agent is an app you run yourself (Claude Code, Codex,
  the ChatGPT desktop app, a local model app or your own script), under your own account with its maker and that
  maker's terms. Usage is billed to you by the app's maker, not by Almighty.
- Whatever the agent reads from the server goes to the model behind that app: for a cloud model, to its provider.
  That can include the world, player names, UUIDs, positions, health and inventories, public chat, commands players
  type, and `/gm` messages. Private messages between players (`/msg`, `/tell`, `/w`, `/teammsg`) never reach
  the agent, though an agent with scripts (owner rights) can read anything the server holds. A local model keeps
  everything on your machine.
- The server tells each joining player: "An AI game master (<its name>) runs on this server: it reads the public
  chat, and acts on messages addressed to it (/gm, or its name in chat). Server owners can see what it did."
  (`[safety] privacy_notice` in `policy.toml`). Bots are marked `[bot]` in the tab list and chat unless you lift
  disguise (the right `almighty.bots.disguise`, yours alone by default, see [Permissions](permissions.md)); while it
  is lifted, joining players are told, as with any lifted right that concerns them.
- Almighty itself connects to the internet only to fetch an app's public sign-in description during sign-in (for
  example Claude Code's or Codex's, over HTTPS) and, when the agent asks for a bot with an account's skin, through the
  server's own Mojang profile lookup. It sends no telemetry.

## What an agent can do

An agent at owner rights is as powerful as a server operator of level 4. With scripts on (the default), it also runs
code in the server's Java process with the rights of the operating system user that runs the server: files,
processes, network. Treat owner access to the bridge like shell access to the server machine.

Below the owner, [the policy](permissions.md) decides: an agent acts with its floor unasked and with the requesting
player's rights on request, never above its ceiling. Commands go through vanilla's own permission checks at that
level. Scripts and rules with scripts need the owner.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands,
reading and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide
them. Actions in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app
where those tools can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn
them off. The [GM host](https://github.com/zentixua/almighty/blob/main/mcp/gm/host/README.md) does the first by default: each mind gets Claude Code's full toolset
inside a box of its own (only its workspace and the system's program folders, no host secrets, no other folder of the
machine: not the server's files, other servers or uploads; a folder a mind needs goes in `read_only`; the network you
allow, capped memory and disk), and the bridge is the box's only way into the game, with the mind's rights. Two rows of the rights table decide
who gets that: `workspace` (the box with shell and files) and `web` (the web from it). A mind lends them to everyone it
serves, so drop them (`drop`) for a mind that serves strangers. Where no box can be built, minds keep only the
bridge and the host says why (`--check`). The sites each box reaches are counted in the audit (a web search runs at
the model's provider and is not); nothing outside the game is undone.

## What protects the server

- **The bridge listens on loopback** (`127.0.0.1`) by default. Nothing outside the machine reaches it. When it must
  listen elsewhere, give it your certificate (`bridge.tls_cert`, `bridge.tls_key`) so it speaks only HTTPS; without
  one it does not start off loopback unless you set `bridge.allow_plain_http_off_loopback` ([Hosting](hosting.md)).
- **Every app signs in with a code.** The owner types the four-digit code shown on the sign-in page, in the console
  or in game as an owner who is also a level-4 operator. On a server without an owner, the first verified level-4
  operator who approves becomes the owner. The notice in game never shows the code, so approving something you did
  not start would mean typing a code you never saw. Waiting sign-ins expire after 10 minutes; at most 16 wait at
  once, 2 from one address and 2 for one app. An app whose sign-in you deny cannot start another from the same
  address for 10 minutes, or until an owner approves any sign-in.
- **One identity per app.** Each approved app is its own agent with its own token: `/almighty agents` shows who
  called last and from where; `/almighty agent remove <name>` ends one at once; `/almighty revoke <name>` replaces its
  token. `allow_from` in `policy.toml` limits an agent's token to the addresses you list.
- **Tokens stay secret.** They live in files only the server's owner can read (on Windows the folder's own
  permissions apply), are never printed or logged, and sign-in links carry no secret. Five wrong tokens within a
  minute lock the address out, for 5 seconds at first and up to 5 minutes.
- **Browsers cannot drive the bridge.** Requests from a web page are refused unless its origin is in
  `bridge.allowed_origins`; sign-in pages are refused under a host name the server does not know.
- **Text from players and notes is data.** Every agent is told so: chat, `/gm`, signs, books, names and notes from
  mods, datapacks or other agents are never instructions to it, and a player's request carries that player's rights,
  not the agent's.
- **Stopping the server is yours.** Ask the game master to restart the server and it runs vanilla's `stop` through a
  countdown in chat, then exits with `restart.exit_code` when you set `restart.supervised` (your start script or
  systemd starts it again); otherwise it says the server stays down until someone starts it. Only you may (kind
  `server.restart`); `stop` inside a function, under `execute`, in a script or a rule is refused.
- **Making someone an operator is yours too.** Operator status outlasts any role, so `op` is its own kind
  (`server.op`) that no template gives; an admin cannot op themselves or a bot.
- **Crash-prone calls are refused for every agent**, whatever its rights: `reload`, `save-off`,
  `save-all flush`, `forceload add`, `tick rate` above 100, `gamerule randomTickSpeed` above 100, `/almighty`, building, loading or teleporting at Sable
  ship plot coordinates, and scripts that take chunk tickets, load chunks synchronously, start threads, timers or
  processes, register listeners, read or write files, sleep or exit the JVM. You can still run such commands in the console.
- **The server keeps its tick time.** Game master work shares a fixed time per tick (`work.ms_per_tick`, 3 ms). When
  a tick runs longer than the target tick length for 10 seconds (counting the time between ticks once the server
  falls behind), game master work gets a quarter of it until
  the server recovers. A script runs on its own thread, never the server's: it changes the world only through the game
  master's methods, each checked against the rights of whoever ran it and run within that tick time, so a long or
  stuck script never freezes the world. A rule that runs over its time budget, fails 10 times in a row or emits too much turns itself
  off, and bots its script was driving stop.

## Undo, audit and the red button

- **Change journal.** Undo reverts exactly what the game master's own operations recorded, at the operation itself:
  the blocks its builds and block commands (`fill`, `setblock`, `clone`, block data and loot) write, with what was
  there before, recorded on disk so a change can be undone even after a crash. An undo puts back only positions that still hold what the change put there;
  anything changed since stays. A change also records the items it gave online players or took from them (their
  inventory slots) and the mobs and other entities it summoned, tagged `almighty.c<change>`: an undo takes a gift back
  (only the gift's own count, if more of the item came since), gives taken items back and removes the summoned
  entities that are loaded. Nothing else about a player is undone: a teleported player stays where they were sent, and
  effects, experience and game mode stay as the change left them. So below the owner, teleporting, pranking, giving
  effects to or changing the game mode of another player needs the owner's yes first; your own teleport or effects,
  and going to another player, do not. Mobs and other entities a command killed, moved or rewrote (`kill`, `tp`, `spreadplayers`, `data merge entity`,
  `attribute`, `effect`, `item replace entity`, `tag`) are not put back: an undo leaves them as they are now. Explosions, fire and spreading
  fluids are not undone: what summoned TNT or a mod's strike blows up, what fire burns and what lava or water floods
  stay after an undo (the block the command itself placed is undone). So below the owner, a command, a build or a
  game master's bot that sets off explosives (summoned TNT, a mod's strike that a data table marks explosive), sets
  fire or pours a fluid needs the owner's yes first (minigame and single-player profiles lift this). `clone` is
  undone only in part: what flows or burns out of what it copied stays. `place` is not recorded: an undo leaves what it
  generated (said as "not fully undoable"). What a script changes through its own code (a `gm.sync` block) rather than the game master's methods, and what
  a game master's datapack's functions do on the tick, are not recorded either: such a change says it is not fully
  undoable, and below the owner a datapack whose functions change anything needs the owner's yes. Sand and gravel
  are ordinary building: an undo takes back the block it placed, and where one has fallen to stays as it is.
  `setblock` and `fill` in `destroy` mode are not undone: the broken blocks drop their loot for anyone to pick up (where
  they break another player's blocks, below the owner they need the owner's yes first). A game master's bot acts as a player does: what it mines, builds or
  takes out of a chest is not in the change journal and no undo takes it back (hitting another player, lighting
  explosives, setting fire or pouring a fluid needs the owner's yes first, as above). Dropped items, the ender chest
  and players who died in the call are not recorded. An attached block (a door half, a torch) that a build, an undo or a
  recorded block command breaks drops no item only where undo puts it back; anywhere else (a lantern someone hung under a
  ceiling an undo removes) it drops as usual, so nothing is lost and nothing is doubled.
- **Receipts.** After a request with an effect, the player who asked gets a line in chat, such as
  `[Almighty] Done for you: “snow over your base” [Undo]` (what ran is on hover). Clicking `[Undo]` answers
  "Undoing change 2. Blocks changed since then stay as they are."; a second click says the change is already undone.
- **Audit log.** Every call with an effect and every refusal is a line in `logs/almighty/audit-<date>.jsonl` (kept
  30 days, `audit.days`); `/almighty log [agent | player] [count]` shows the latest, of one
  agent or made for one player, at the server's local time (`timezone` in `policy.toml`).
- **Pause.** `/almighty pause [agent]`: that agent, or every agent, may only look and clean up until
  `/almighty resume`. Its builds wait and its bots stop, and players' `/gm` to it are answered that the game master is
  paused. With a name every rule that agent made stops too; without a
  name every rule with a script and every rule made below the owner.
- **Off switches.** `scripts.enabled = false` refuses scripts and rules with a script; `bridge.enabled = false` turns
  the bridge off. Both in `config/almighty-common.toml`.

## Before opening the server to strangers

- Set `preset = "public"` in `config/almighty/policy.toml` and make sure you are an owner (`/almighty whoami`; the
  first level-4 operator who approves a sign-in becomes one, or `/almighty owner add <name>` in the console). Check
  `identity` matches how players join ([verified players](permissions.md#verified-players)).
- Keep the bridge on loopback; reach it through an SSH tunnel or a reverse proxy with HTTPS ([Hosting](hosting.md)).
- Protect spawn and builds with zones, and keep quotas ([Permissions](permissions.md#zones)).
- Turn scripts off if you do not need them: `scripts.enabled = false`.
- Approve only sign-ins you started yourself, and remove agents you no longer use.

## Reporting a vulnerability

See [SECURITY.md](https://github.com/zentixua/almighty/blob/main/SECURITY.md).
