# Configuration

English · [Русский](../ru/reference/configuration.md)

The mod's settings files: `config/almighty-common.toml` on the server and `config/almighty-client.toml` on a
player's computer. Policy (who may do what) is in [`policy.toml`](policy.md).

## `config/almighty-common.toml`

Written with comments on first start. The server rereads the file within seconds of a change; the Applies column says
whether a change takes effect then, only when the server starts again, or only for companions opened after it. On
Fabric a file with a mistake keeps the current settings, and the log names the key. A key this version does not have
(an older setting, a mistyped name) does nothing and is named in the log when the server starts, with the one that
took its place if there is one; NeoForge also takes its line out of the file, without a name when you edit the file
while the server runs, and keeps the old file beside it (`almighty-common-1.toml.bak`). An owner (or a role holding
`almighty.file.settings`) can also change these settings by asking the game master, except the machine's own keys
(where the bridge listens, its certificate, public addresses, the restart supervision and the on and off switches),
which change only by hand. The game master's names are in `policy.toml` (`[agents.<name>]`, see
[`policy.toml`](policy.md#agentsname)).

| Key | Default | Applies | Meaning |
|---|---|---|---|
| `bridge.enabled` | `true` | Restart | Start the bridge (the HTTP server the game master and other agents connect to). |
| `bridge.host` | `"127.0.0.1"` | Restart | Address the bridge listens on. Keep it on loopback, or on a network only the server machine reaches, such as a Docker container address whose port is not published ([Hosting](../admin/hosting.md)). |
| `bridge.port` | `25650` | Restart | Bridge port. While it is this default and another server of the machine has it, the next free one is used. |
| `bridge.allowed_origins` | `[]` | Restart | Browser origins allowed to call the bridge, for example `"https://example.org"`. Requests from other web pages are refused; agents send no origin. |
| `bridge.public_url` | `""` | Restart | The public HTTPS address when a reverse proxy or tunnel puts the bridge on the internet, for example `"https://mc.example.org"`. Sign-in pages and `/almighty connect` use it. |
| `bridge.tls_cert` | `""` | Restart | Your certificate chain (PEM, for example `fullchain.pem`), relative to the server folder. With `tls_key`, the bridge speaks only HTTPS. |
| `bridge.tls_key` | `""` | Restart | The matching unencrypted PKCS#8 private key (PEM, `BEGIN PRIVATE KEY`). |
| `bridge.allow_plain_http_off_loopback` | `false` | Restart | Without TLS the bridge starts only on loopback. `true` starts it on another `bridge.host` without TLS, for a network only the server machine reaches (a container's private address whose port is not published). Never on a public address. |
| `bridge.integrated` | `true` | Restart | Start the bridge, and with it the installed game master, in single-player and LAN worlds too, on loopback only. |
| `bridge.call_threads`, `bridge.call_queue` | `8`, `64` | Restart | Threads for ordinary calls and how many may wait for one; past the queue the bridge answers busy (503) at once. Measured: 8 threads serve hundreds of conversations. |
| `bridge.wait_threads`, `bridge.wait_queue` | `64`, `64` | Restart | Threads for calls that wait for a job or a player's answer: one per call waiting at once. |
| `bridge.poll_threads`, `bridge.poll_queue` | `128`, `128` | Restart | Threads for standing polls (`events` and the GM host's `host.poll` with a wait): one per standing poll. Keep the queue at least the threads. |
| `work.ms_per_tick` | `3.0` | At once | Time per server tick that builds, undos, pictures and other world calls get however busy the server is, in ms (0.5 to 20). In the time the server would sleep between ticks they work on, whatever this says. |
| `work.build_max_blocks` | `2000000` | At once | Most block positions in one build or one saved place. A saved place takes about 0.3 KB of memory a position while its file is written or read: 640 MB for 2,000,000. |
| `work.max_chunks` | `0` | Restart | Most chunks the game master keeps loaded at once for builds and prepared areas, counting a ring of neighbouring chunks. `0`: half the server's heap at 512 KiB a chunk (4096 chunks with 4 GB), and never below 1500. That is also the most it can be; a value above it is replaced by the default. A large value adds that many chunk tickets at once when a big area is prepared. When too few are left, prepared areas nobody has used for 5 minutes give theirs up, the longest unused first, and whoever prepared them is told. |
| `work.jobs_per_scope`, `work.jobs_per_agent` | `32`, `256` | Restart | Jobs (builds, undos, pictures) one scope of an agent (a mind, a helper of it), and all its scopes together, may have waiting or running; more are refused until some finish. |
| `feed.lag_ms` | `1000` | At once | Write a `lag` event when more than this many ms pass between two ticks. |
| `feed.gm_messages` | `120` | At once | Messages one player may address to the game master per hour; more get a reply from the server saying when they can write again and never reach the agent. The server's owners have no limit. |
| `feed.default_agent` | `"gm"` | At once | The agent that receives messages addressed to the game master while it runs (made a call in the last minute). It is also the GM host's agent (`minds.host_agent`): lines it gets go to minds by rules. Otherwise they go to the owner's own app (an agent with ceiling `owner`) that runs. |
| `feed.away_seconds` | `30` | At once | If the agent has not read a message after this many seconds, the server tells the player the game master is away (the message is kept). |
| `minds.host_agent` | `"gm"` | At once | The agent the GM host runs as: only it reads the minds' lines (`host.*`), and each mind acts as it, with that mind's own token. |
| `minds.quiet_s` | `0` | At once | A person's lines to a mind that follow each other within this many seconds reach it together, as one turn, each unchanged (`0`: each at once; a line that arrives while a turn runs joins that turn anyway). Raise it when an input splits one thought into fast lines (a relay that cuts long messages). |
| `minds.person_budget_usd` | `0` | New companions | What one person's companion mind may spend with everything it opens, in USD (0: no limit). Past it their lines wait and they see that the budget is used. |
| `minds.open_guest`, `minds.open_member`, `minds.open_builder` | `0`, `1`, `3` | At once | Live minds a guest, member or builder may have open (opened by their own call or for them); admins and owners have no bound. |
| `streams.max_events` | `50000` | At once | Events kept in the world's streams (`<world>/almighty/streams/`: what players said to the game master, chat, game events, what each player was shown, how their game ran). Past it the stream with the most events loses its oldest, so a busy one (bots at work) does not push out what people said (all `seen/<player>` count as one); a reader is told how many events went. |
| `streams.days` | `7` | At once | Days an event stays in the streams. |
| `streams.kept_lines` | `8` | At once | Lines kept for a player who is offline (the game master's lines to them, receipts, dropped requests) and shown at their next join. Past it the oldest are left out, and the player is told how many. |
| `consistency.hold_seconds` | `60` | At once | The game master's block work holds its place while it runs and this many seconds after: another request there is refused as busy and the game master tells its player whose work is there, so two requests never silently overwrite each other. One conversation of the game master never blocks itself; two do hold each other off, also for one player. 0: off. |
| `consistency.global_window_seconds` | `60` | At once | When another request changes the same global setting (time, weather, a game rule, difficulty, the world border) within this many seconds of a player's request, the server tells that player, and the mind that did it, what holds now. 0: never. |
| `audit.days` | `30` | Restart | Days of audit log kept in `logs/almighty/`. |
| `journal.max_days` | `30` | At once | Days of changes kept undoable. Older changes are dropped, and the server log says how many. |
| `journal.max_mb` | `256` | At once | Megabytes of changes kept undoable on disk; beyond it the oldest go first. One change records at most half of it. 4 million changed blocks take about 48 MB. |
| `scripts.enabled` | `true` | At once | Groovy scripts and rules with a script. Off: both are refused, and saved rules with a script stay in the file but do not load. |
| `scripts.threads` | `2` | At once | How many game master scripts may compute when another wants to start (1 to 16); it waits until one is done or waits itself. A script that sleeps, waits for a call's answer or is paused does not count. Each script runs on its own thread, never the server's, so a long script never freezes the world. |
| `packs.host` | `true` | Restart | Serve the game master's resource packs on the game port of a dedicated server (HTTP on the same port as Minecraft; players fetch them at the address they joined with). Off: only `packs.public_url`. |
| `packs.public_url` | `""` | At once | Where players download packs when they cannot reach the game port over HTTP (behind Velocity or BungeeCord, a Minecraft-only tunnel, a CDN): a base URL serving `<world>/almighty/packs/<sha1>.zip`, for example `"https://packs.example.org/"`. Empty: the game port. |
| `clients.enabled` | `true` | At once | Programs the game master runs on the clients of players who have Almighty installed. Off: every one that is kept running ends within a few seconds (one run once, within 30) and none starts; they are kept, and run again once this is on. |
| `clients.record` | `true` | At once | Keep a record of how smoothly each player's game runs and what of the server's their game does not show: one line a minute on the stream `seen/<player>`, so that "it lagged" and "I did not see it" can be answered afterwards. The numbers come from clients with Almighty installed, whose players can turn that off for themselves. |
| `restart.supervised` | `false` | At once | Whether something starts the server again after it stops (a start script that loops, a systemd unit with `Restart=`, a Docker restart policy, a panel). The server cannot see that itself. `true`: your stop through the game master ends with `restart.exit_code`, so the supervisor starts it again. `false`: it stops as `stop` does, and the game master tells you it stays down. |
| `restart.exit_code` | `75` | At once | The exit code of a supervised stop (75 is restarted by systemd's `Restart=on-failure` and by loops that stop only on 0). |
| `restart.countdown_seconds` | `10` | At once | Seconds of countdown in chat before the server stops. |
| `bots.max` | `8` | At once | Most bots on the server at once (up to 10 000). A bot costs the server as much as a player: `bots.ms_per_tick` bounds only the bots' own actions, while the chunks around each bot load and tick as a player's do. |
| `bots.ms_per_tick` | `10.0` | At once | Time per server tick for all bots together, in ms (1 to 40). Past it, bots take turns and some skip a tick, so all bots hold a tick at most that long plus one bot's tick. |
| `bots.marker` | `"[bot]"` | At once | Marker before a bot's name in the tab list and chat. Empty means the default: a bot shows unmarked only through the `bots.disguise` row, which players are told of. |
| `voice.enabled` | `true` | At once | Voice to the game master for players whose client has Almighty. Needs the owner's ElevenLabs key ([Voice](../features/voice.md)); without a key voice is off. |
| `voice.player_minutes_per_hour` | `60` | At once | Minutes of speech each player may send in any hour (0 to 600). |
| `voice.server_minutes_per_day` | `600` | At once | Minutes of speech the whole server may send in any 24 hours (0 to 14400). |
| `voice.utterance_seconds` | `60` | At once | The longest voice message, in seconds. Each message reserves this much of the minutes until the client reports its length, and counts at least 15 seconds. |
| `voice.model` | `"auto"` | At once | ElevenLabs' realtime speech-to-text model: `auto` for the newest this release knows, or a model id to pin one. |

## `config/almighty-client.toml`

The optional client part's settings, on a player's computer (on NeoForge also in the mod list's settings screen).

| Key | Default | Meaning |
|---|---|---|
| `voice.microphone` | `""` | Part of the microphone's name; empty: the system default. |
| `voice.language` | `"auto"` | The languages you speak, the main one first (ISO 639-1 codes: `"ru"` or `"ru, en, uk"`); no other is recognised. `auto`: those of your computer, its keyboard layouts and your game; detected where these are only English. |
| `voice.show_hint` | `true` | Show once where to set the voice key when a server offers voice. |
| `programs.from_servers` | `true` | A server's game master may run programs in your game: windows, effects, help with settings. They reach the game alone, not your computer, and end when you leave. The pause menu lists them, each with a Stop. |
| `host.show_window` | `true` | Show a window when the game master of your world, or of a server you own, is not installed yet. |
| `record.to_servers` | `true` | Tell a server that keeps a record how smoothly your game runs and what of the server's it does not show, so that its game master can say why the game lagged or why you did not see something. Numbers and names of the game's own things alone: nothing you type or read. |

See also: [`policy.toml`](policy.md) · [Files](files.md) · [Performance](../admin/performance.md)
