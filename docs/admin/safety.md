# Safety and security

English · [Русский](../ru/admin/safety.md)

What the AI is, what a connected agent can do, and what protects the server from it and from players. For the
server owner.

## What the AI is

- Almighty contains no AI model and calls no AI service. The agent is an app you run yourself (Claude Code, Codex,
  the ChatGPT desktop app, a local model app or your own script), under your own account with its maker and that
  maker's terms. Usage is billed to you by the app's maker, not by Almighty.
- Whatever the agent reads from the server goes to the model behind that app: for a cloud model, to its provider. That
  can include the world, player names, UUIDs, positions, health and inventories, public chat, commands players type
  (without their free text), and `/gm` messages. Private messages between players (`/msg`, `/tell`, `/w`, `/teammsg`) do
  not reach the agent, though an agent with scripts (owner rights) can read anything the server holds, and a [program on
  a player's client](../features/client-programs.md) what that player's game holds, private messages included. A local
  model keeps everything on your machine.
- The server tells each player on their first join: "Almighty, an AI game master, plays on this server. It reads public
  chat and answers what is meant for it: /gm \<text>, its name in chat, your next lines for a few minutes after it talks
  to you, and all your chat while you are the only one online. The server's owners can see what it does."
  (`[safety] privacy_notice` in `policy.toml`; the name is the agent's). Bots are marked `[bot]` in the tab list and
  chat unless you lift disguise (the right `almighty.bots.disguise`, yours alone by default, see
  [Permissions](permissions.md)); while it is lifted, joining players are told, as with any lifted right that concerns
  them.
- Almighty itself connects to the internet only to fetch an app's public sign-in description during sign-in (for
  example Claude Code's or Codex's, over HTTPS) and, when the agent names a player the server does not know, through the
  server's own Mojang profile lookup. With voice on, the server also asks ElevenLabs for a one-time token on your
  key for each voice message ([Privacy](privacy.md)). It sends no telemetry.

## What an agent can do

An agent at owner rights is as powerful as a server operator of level 4. With scripts on (the default), it also runs
code in the server's Java process with the rights of the operating system user that runs the server: files,
processes, network. Treat owner access to the bridge like shell access to the server machine.

Below the owner, [the policy](permissions.md) decides: an agent acts with its floor unasked and with the requesting
player's rights on request, never above its ceiling. Commands go through vanilla's own permission checks at that
level. Scripts and rules with scripts need the owner.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands,
reading and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them.
Actions in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where
those tools can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them
off. The [GM host](../install/gm-host.md#the-workspace) does the first by default: each mind gets Claude Code's full
toolset inside a box of its own (only its workspace, a temp folder of its own and the system's program folders, no
host secrets, no other folder of the machine: not the server's files, other servers or uploads; a folder a mind needs
goes in `read_only`; the network you allow, capped memory and disk), and the bridge is the box's only way into the
game, with the mind's rights. Two rows of the rights table decide who gets that: `workspace` (the box with shell and
files) and `web` (the web from it). A mind lends them to everyone it serves, so drop them (`drop`) for a mind that
serves strangers. Where no box can be built, minds keep only the bridge and the host says why (`--check`). The sites
each box reaches are counted in the audit (a web search runs at the model's provider and is not); nothing outside the
game is undone.

## What protects the server

- **The bridge listens on loopback** (`127.0.0.1`) by default. Nothing outside the machine reaches it. When it must
  listen elsewhere, give it your certificate (`bridge.tls_cert`, `bridge.tls_key`) so it speaks only HTTPS; without
  one it does not start off loopback unless you set `bridge.allow_plain_http_off_loopback`
  ([Hosting](hosting.md)).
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
  countdown in chat, then exits with `restart.exit_code` when you set `restart.supervised` (your start script or systemd
  starts it again); otherwise it says the server stays down until someone starts it. Only you may (kind
  `server.restart`). A rule's `stop` command (decided with the rights of whoever made it) or a script's
  `gm.command('stop')` (a rule script needs only `engine`, code in the server) goes through the same countdown on its
  own line; `stop` inside a function or under `execute` is refused, since vanilla would halt at once.
- **Making someone an operator is yours too.** Operator status outlasts any role, so `op` is its own kind
  (`server.op`) that no template gives; an admin cannot op themselves or a bot.
- **A large structure does not stop the server.** `place jigsaw` and `place structure` from the game master find their
  pieces on a thread of their own and put them down over several ticks, within `work.ms_per_tick` plus at most one
  piece, or one chunk of a structure. The chunks a jigsaw's pieces reach are loaded first; `place structure` still
  needs its whole area loaded, as in the game. What the game runs itself still
  happens in one tick: a player's own command, a data pack's function, and these two behind `execute store` or `return`.
- **Crash-prone calls are refused for every agent**, whatever its rights: `forceload add`, `reload` and `datapack
  enable|disable` inside a function or behind `execute` (on their own line the server runs them safely: a reload off
  the tick, `forceload add` after loading its chunks in the background), `locate biome` and `locate structure` inside
  a function, a rule or behind `execute store` (in a `command` call, `execute in|at|positioned` included, the server
  searches off the tick and the answer waits for it, up to 30 seconds, then names the job that goes on; one search
  ends after 60 seconds), `gamerule randomTickSpeed` above 4096 (about one random tick per block per tick: saved in
  the world, a higher value could stop the server at every start), command chain length or forks above 1 048 576,
  `/almighty`, building, loading or teleporting at Sable ship plot coordinates, and scripts that take chunk tickets,
  load chunks synchronously, start threads or timers, register listeners, write the running
  world's region files (reading them, and a copy of a world elsewhere, is fine) or exit the JVM; rules
  and `gm.sync` blocks also may not sleep, start processes or read and write files, since the world waits for them (a
  script call without a `gm.sync` block may). You can still run such commands in the console.
- **The server keeps its tick time.** Game master work runs in the time the server would sleep between ticks, and on a
  busy server in a fixed time per tick (`work.ms_per_tick`, 3 ms), whatever the server's own tick time: Almighty never
  switches itself off or slows down on lag, which anyone able to lag the server could abuse. A script runs on its own
  thread, never the server's: it changes the world only through the game master's methods, each checked against the
  rights of whoever ran it and run within that time, so a long or stuck script never freezes the world. A rule that
  runs over its time budget, fails 10 times in a row or emits too much turns itself off, and bots its script was
  driving stop. Bots share their own time per tick (`bots.ms_per_tick`, 10 ms) and take turns past it, however many
  there are.

## Reporting a vulnerability

See [SECURITY.md](https://github.com/zentixua/almighty/blob/main/SECURITY.md).

See also: [Before opening the server to strangers](public-server.md) · [Audit, undo and the stop
button](audit-and-undo.md) · [How permissions work](permissions.md)
