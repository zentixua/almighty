# Configuration

English · [Русский](../ru/guide/configuration.md)

## `config/almighty-common.toml`

Written with comments on first start. Edit it while the server is stopped, or restart afterwards: some settings apply
at once, but the bridge settings are read only when the server starts. The game master's names are in `policy.toml`
(`[agents.<name>]`, see [Permissions](permissions.md)). On Fabric a file with a
mistake keeps the current settings, and the log names the key.

| Key | Default | Meaning |
|---|---|---|
| `bridge.enabled` | `true` | Start the bridge (the HTTP server the agents connect to) on a dedicated server. |
| `bridge.host` | `"127.0.0.1"` | Address the bridge listens on. Keep it on loopback, or on a network only the server machine reaches, such as a Docker container address whose port is not published ([Hosting](../admin/hosting.md)). |
| `bridge.port` | `25650` | Bridge port. |
| `bridge.allowed_origins` | `[]` | Browser origins allowed to call the bridge, for example `"https://example.org"`. Requests from other web pages are refused; agents send no origin. |
| `bridge.public_url` | `""` | The public HTTPS address when a reverse proxy or tunnel puts the bridge on the internet, for example `"https://mc.example.org"`. Sign-in pages and `/almighty connect` use it. |
| `bridge.tls_cert` | `""` | Your certificate chain (PEM, for example `fullchain.pem`), relative to the server folder. With `tls_key`, the bridge speaks only HTTPS. |
| `bridge.tls_key` | `""` | The matching unencrypted PKCS#8 private key (PEM, `BEGIN PRIVATE KEY`). |
| `bridge.allow_plain_http_off_loopback` | `false` | Without TLS the bridge starts only on loopback. `true` starts it on another `bridge.host` without TLS, for a network only the server machine reaches (a container's private address whose port is not published). Never on a public address. |
| `bridge.integrated` | `false` | Also start the bridge in single-player and LAN worlds, on loopback only. |
| `bridge.call_threads`, `bridge.call_queue` | `8`, `64` | Threads for ordinary calls and how many may wait for one; past the queue the bridge answers busy (503) at once. Measured: 8 threads serve hundreds of workers. |
| `bridge.wait_threads`, `bridge.wait_queue` | `64`, `64` | Threads for calls that wait for a job or a player's answer: one per worker waiting at once. |
| `bridge.poll_threads`, `bridge.poll_queue` | `128`, `128` | Threads for standing polls (`events` and the GM host's `host.poll` with a wait): one per standing poll. Keep the queue at least the threads. |
| `work.ms_per_tick` | `3.0` | Time per server tick for builds, undos, pictures and other world calls, in ms (0.5 to 20). When the server lags, the game master gets a quarter of it until the server recovers. |
| `work.build_max_blocks` | `2000000` | Most block positions in one build. |
| `work.max_chunks` | `1500` | Most chunks the game master keeps loaded at once for builds and prepared areas, counting a ring of neighbouring chunks. |
| `work.jobs_per_worker`, `work.jobs_per_agent` | `32`, `256` | Jobs (builds, undos, pictures) one worker of an agent, and all its workers together, may have waiting or running; more are refused until some finish. |
| `feed.lag_ms` | `1000` | Write a `lag` event when more than this many ms pass between two ticks. |
| `feed.gm_messages` | `120` | Messages one player may address to the game master per hour; more get a reply from the server saying when they can write again and never reach the agent. The server's owners have no limit. |
| `feed.default_agent` | `"gm"` | The agent that receives messages addressed to the game master while it runs (made a call in the last minute). It is also the GM host's agent (`minds.host_agent`): lines it gets go to minds by rules. Otherwise they go to the owner's own app (an agent with ceiling `owner`) that runs. |
| `feed.away_seconds` | `30` | If the agent has not read a message after this many seconds, the server tells the player the game master is away (the message is kept). |
| `minds.host_agent` | `gm` | The agent the GM host runs as: only it reads the minds' lines (`host.*`), and each mind acts as it, with that mind's own token. |
| `minds.quiet_s` | `0` | A person's lines to a mind that follow each other within this many seconds reach it together, as one turn, each unchanged (`0`: each at once; a line that arrives while a turn runs joins that turn anyway). Raise it when an input splits one thought into fast lines (a relay that cuts long messages). |
| `minds.person_budget_usd` | `0` | What one person's companion mind may spend with everything it opens, in USD (0: no limit). Past it their lines wait and they see that the budget is used. |
| `minds.open_guest`, `minds.open_member`, `minds.open_builder` | `0`, `1`, `3` | Live minds a guest, member or builder may have open (opened by their own call or for them); admins and owners have no bound. |
| `streams.max_events` | `50000` | Events kept in the world's streams (`<world>/almighty/streams/`: what players said to the game master, chat, game events, what each player was shown). Past it the oldest go; a reader is told how many it missed. |
| `streams.days` | `7` | Days an event stays in the streams. |
| `streams.kept_lines` | `8` | Lines kept for a player who is offline (the game master's lines to them, receipts, dropped requests) and shown at their next join. Past it the oldest are left out, and the player is told how many. |
| `consistency.hold_seconds` | `60` | The game master's block work for one player's request holds its place while it runs and this many seconds after: another player's request there is refused as busy and the game master tells that player whose work is there, so two requests never silently overwrite each other. One player's own requests never block each other. 0: off. |
| `consistency.global_window_seconds` | `60` | When another request changes the same global setting (time, weather, a game rule, difficulty, the world border) within this many seconds of a player's request, the server tells that player what holds now. 0: never. |
| `consistency.global_settle_ms` | `1000` | A change of a global setting answers the game master after this many ms (counted in server ticks of 50 ms), with the state then, so it tells its player the true end state. |
| `audit.days` | `30` | Days of audit log kept in `logs/almighty/`. |
| `journal.max_days` | `30` | Days of changes kept undoable. Older changes are dropped, and the server log says how many. |
| `journal.max_mb` | `256` | Megabytes of changes kept undoable on disk; beyond it the oldest go first. One change records at most half of it. 4 million changed blocks take about 73 MB. |
| `scripts.enabled` | `true` | Groovy scripts and rules with a script. Off: both are refused, and saved rules with a script stay in the file but do not load. |
| `scripts.threads` | `2` | How many game master scripts run at once (1 to 16), each on its own thread, never the server's, so a long script never freezes the world. More wait for a free one. |
| `packs.host` | `true` | Serve the game master's resource packs on the game port of a dedicated server (HTTP on the same port as Minecraft; players fetch them at the address they joined with). Off: only `packs.public_url`. |
| `packs.public_url` | `""` | Where players download packs when they cannot reach the game port over HTTP (behind Velocity or BungeeCord, a Minecraft-only tunnel, a CDN): a base URL serving `<world>/almighty/packs/<sha1>.zip`, for example `"https://packs.example.org/"`. Empty: the game port. |
| `restart.supervised` | `false` | Whether something starts the server again after it stops (a start script that loops, a systemd unit with `Restart=`, a Docker restart policy, a panel). The server cannot see that itself. `true`: your stop through the game master ends with `restart.exit_code`, so the supervisor starts it again. `false`: it stops as `stop` does, and the game master tells you it stays down. |
| `restart.exit_code` | `75` | The exit code of a supervised stop (75 is restarted by systemd's `Restart=on-failure` and by loops that stop only on 0). |
| `restart.countdown_seconds` | `10` | Seconds of countdown in chat before the server stops. |
| `bots.max` | `8` | Most bots on the server at once. A bot costs the server as much as a player. |
| `bots.marker` | `"[bot]"` | Marker before a bot's name in the tab list and chat. Empty means the default: a bot shows unmarked only through the `bots.disguise` row, which players are told of. |

## Product defaults: `[defaults]` in `policy.toml`

Every number that shapes what players and agents may do is a default you can change in `config/almighty/policy.toml`
under `[defaults]` (the file lists them, commented, with today's values). Raising one counts as granting more when the
game master proposes the change, so it waits for you.

| Key | Default | Meaning |
|---|---|---|
| `script_ms_below_owner` | `50` | How long one `gm.sync` block of a script you approved may hold the server thread when someone below the owner runs it, in ms. Your own blocks may take up to 1 s. |
| `rule_budget_ms_below_owner` | `2.5` | A rule's time per tick, in ms, when it was made below the owner. |
| `rule_ttl_days_below_owner` | `7` | How long a rule made below the owner lives at most, in days. |
| `max_rules` | `100` | Rules on the server at once. |
| `max_areas_per_agent` | `16` | Areas one agent may keep loaded at once. |
| `conversation_seconds` | `180` | After the game master spoke to a player, how long that player's chat is meant for it without its name. |
| `admin_asks_per_hour` | `20` | Requests above a player's rights put to the admins per hour, all players together. |
| `admin_ask_minutes` | `10` | One such request per player in this many minutes; also the window for `direct_asks_per_admin`. |
| `direct_asks_per_admin` | `3` | Direct chat questions to one admin in `admin_ask_minutes`; the rest wait in `/almighty inbox`. |
| `owner_asks_per_hour` | `6` | The one-line questions to an owner per hour. |
| `digest_minutes` | `10` | The admins' quiet summary line of waiting requests, at most this often. |
| `lag_margin_ms` | `0` | The lag guard turns on when a tick runs this many ms longer than its target (50 ms at 20 ticks a second), counting the time between ticks when the server falls more than one tick a second behind. A modpack server that always runs a little slow can raise it. |
| `lag_hold_seconds` | `10` | How long the tick must stay over (or back under) that line before the guard turns on (or off). |
| `lag_pauses_rules` | `true` | While the guard is on, rules made below the owner pause and the bots they drive stop. The game master's own work is always cut to a quarter while it is on. |
| `norms_max_chars` | `1000` | The house norms' length in characters. The game master reads them beside every message addressed to it, so longer norms cost more of its attention. |
| `max_files` | `2000` | Files the game masters may keep in the world (memory, games, skills, notes; not the owner's tables). |

## Stability caps

These protect the server from crashing or stalling and are not settings: a script runs on its own thread and reaches the
world only through the game master's methods within the tick budget, a `gm.sync` block on the server thread never runs
past 1 s, a script that does not stop within 8.5 s of being told is given up (its thread keeps a slot until it ends),
the game master keeps at most `work.max_chunks` chunks loaded and releases at most 64 a tick, one `fill` or `clone` call
reaches at most 131 072 positions, a function runs at most its line cap, a rule turns itself off past its time budget,
10 errors in a row or 200 script emits in a second, a player has at most 3 questions waiting (1000 in all), and the deny
list (`forceload add`, far coordinates) holds for every agent; `stop` only goes through the countdown and stays yours
unless you lift it.

## Files Almighty keeps

| Path | What |
|---|---|
| `config/almighty/policy.toml` | Who may do what ([Permissions](permissions.md)). |
| `config/almighty/policy.history/` | The previous versions of `policy.toml` (50 kept). |
| `config/almighty/token` | The token of the agent `gm`. |
| `config/almighty/agents/<name>.token` | One token per other agent. Tokens are 32 random bytes in hex; on Linux and macOS only the file's owner can read them. They are never printed or logged. |
| `config/almighty/oauth/` | Signed-in apps and their hashed refresh tokens. |
| `config/almighty/roles.json` | Roles given with `/almighty role`. |
| `config/almighty/rules/` | Your own rules as JSON files; `default-route.json` here replaces the default route of players' lines to their companion minds (`{"rules": []}` turns it off). |
| `config/almighty/scripts/` | Scripts you approve to run by name; `approved.json` holds their hashes. |
| `<world>/almighty/rules.json` | Rules saved with the world. |
| `<world>/almighty/files/` | The game masters' files (`file` tool): memory about players, games, skills, notes, facts about places; every version kept. |
| `<world>/almighty/minds.json`, `<world>/almighty/scopes.json` | The live minds and the scope tree (what each mind and agent runs). |
| `<world>/almighty/changes/` | The change journal: every block the game master wrote, for undo. Kept for `journal.max_days` and up to `journal.max_mb`. |
| `<world>/almighty/streams/` | The streams: what players said to the game master, chat, game and server events, what each player was shown; one JSON event per line, kept for `streams.days` and up to `streams.max_events`. |
| `logs/almighty/audit-<date>.jsonl` | One line per call with an effect and per refusal. |

Back up `config/almighty/` with the server; anyone who reads a token file controls the server.
