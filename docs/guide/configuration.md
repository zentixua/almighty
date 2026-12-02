# Configuration

English · [Русский](configuration.ru.md)

## `config/almighty-common.toml`

Written with comments on first start. Edit it while the server is stopped, or restart afterwards: some settings apply
at once, but the bridge settings and the chat names are read only when the server starts. On Fabric a file with a
mistake keeps the current settings, and the log names the key.

| Key | Default | Meaning |
|---|---|---|
| `bridge.enabled` | `true` | Start the bridge (the HTTP server the agents connect to) on a dedicated server. |
| `bridge.host` | `"127.0.0.1"` | Address the bridge listens on. Keep it on loopback, or on a network only the server machine reaches, such as a Docker container address whose port is not published ([Hosting](hosting.md)). |
| `bridge.port` | `25650` | Bridge port. |
| `bridge.allowed_origins` | `[]` | Browser origins allowed to call the bridge, for example `"https://example.org"`. Requests from other web pages are refused; agents send no origin. |
| `bridge.public_url` | `""` | The public HTTPS address when a reverse proxy or tunnel puts the bridge on the internet, for example `"https://mc.example.org"`. Sign-in pages and `/almighty connect` use it. |
| `bridge.tls_cert` | `""` | Your certificate chain (PEM, for example `fullchain.pem`), relative to the server folder. With `tls_key`, the bridge speaks only HTTPS. |
| `bridge.tls_key` | `""` | The matching unencrypted PKCS#8 private key (PEM, `BEGIN PRIVATE KEY`). |
| `bridge.allow_plain_http_off_loopback` | `false` | Without TLS the bridge starts only on loopback. `true` starts it on another `bridge.host` without TLS, for a network only the server machine reaches (a container's private address whose port is not published). Never on a public address. |
| `bridge.integrated` | `false` | Also start the bridge in single-player and LAN worlds, on loopback only. |
| `bridge.call_threads`, `bridge.call_queue` | `8`, `64` | Threads for ordinary calls and how many may wait for one; past the queue the bridge answers busy (503) at once. Measured: 8 threads serve hundreds of workers. |
| `bridge.wait_threads`, `bridge.wait_queue` | `64`, `64` | Threads for calls that wait for a job, a player's answer or a web page: one per worker waiting at once. |
| `bridge.poll_threads`, `bridge.poll_queue` | `128`, `128` | Threads for standing polls (`events` and `requests.take` with a wait): one per standing poll. Keep the queue at least the threads. |
| `work.ms_per_tick` | `3.0` | Time per server tick for builds, undos, pictures and other world calls, in ms (0.5 to 20). When the server lags, the game master gets a quarter of it until the server recovers. |
| `work.build_max_blocks` | `2000000` | Most block positions in one build. |
| `work.max_chunks` | `1500` | Most chunks the game master keeps loaded at once for builds and prepared areas, counting a ring of neighbouring chunks. |
| `work.jobs_per_worker`, `work.jobs_per_agent` | `32`, `256` | Jobs (builds, undos, pictures) one worker of an agent, and all its workers together, may have waiting or running; more are refused until some finish. |
| `feed.lag_ms` | `1000` | Write a `lag` event when more than this many ms pass between two ticks. |
| `feed.names` | `["almighty", "алмайти"]` | Words that address the game master in public chat (any case; stretched letters are ignored), besides its `display_name`. |
| `feed.typo_names` | `["almighty"]` | Longer names also recognised with one typo (first letter exact). Use only names that are not one letter away from a real word. Empty: none. |
| `feed.gm_messages` | `120` | Messages one player may address to the game master per hour; more get a reply from the server saying when they can write again and never reach the agent. The server's owners have no limit. |
| `feed.default_agent` | `"gm"` | The agent that receives messages addressed to the game master while it runs (made a call in the last minute). Otherwise they go to the owner's own app (an agent with ceiling `owner`) that runs; `/gm @<agent> <text>` picks another. |
| `feed.away_seconds` | `30` | If the agent has not read a message after this many seconds, the server tells the player the game master is away (the message is kept). |
| `feed.max_open_requests` | `512` | Players' requests open at once. Past it the oldest waiting one is dropped and its player told; if all are being answered, the new message is. |
| `feed.request_idle_minutes` | `60` | A waiting request nobody took, with no new message for this long, is dropped and its player told. |
| `consistency.hold_seconds` | `60` | The game master's block work for one player's request holds its place while it runs and this many seconds after: another player's request there is refused as busy and the game master tells that player whose work is there, so two requests never silently overwrite each other. One player's own requests never block each other. 0: off. |
| `consistency.global_window_seconds` | `60` | When another request changes the same global setting (time, weather, a game rule, difficulty, the world border) within this many seconds of a player's request, the server tells that player what holds now. 0: never. |
| `consistency.global_settle_ms` | `1000` | A change of a global setting answers the game master after this many ms (counted in server ticks of 50 ms), with the state then, so it tells its player the true end state. |
| `audit.days` | `30` | Days of audit log kept in `logs/almighty/`. |
| `journal.max_days` | `30` | Days of changes kept undoable. Older changes are dropped, and the server log says how many. |
| `journal.max_mb` | `256` | Megabytes of changes kept undoable on disk; beyond it the oldest go first. One change records at most half of it. 4 million changed blocks take about 73 MB. |
| `scripts.enabled` | `true` | Groovy scripts and rules with a script. Off: both are refused, and saved rules with a script stay in the file but do not load. |
| `bots.max` | `8` | Most bots on the server at once. A bot costs the server as much as a player. |
| `bots.marker` | `"[bot]"` | Marker before a bot's name in the tab list and chat. Empty: no marker. |
| `bots.allow_disguise` | `false` | Allow a bot without the marker, or with the name or skin of a player the server knows. The bot keeps its own UUID and gives a name up when that player joins. |
| `display_name` | `"Almighty"` | The game master's name as players see it: its chat lines ("Almighty: …", "Almighty → you: …" for a private answer), the server's questions and notices, and the source of its commands. 2 to 24 letters, digits, spaces, `_`, `'` or `-`; anything else falls back to "Almighty". Replaces the old `name` setting. |
| `name` | `""` | The old name (`"Claude"` on installs from before `display_name`): still a word that addresses the game master in chat, shown nowhere. Empty: none. |

## Files Almighty keeps

| Path | What |
|---|---|
| `config/almighty/policy.toml` | Who may do what ([Permissions](permissions.md)). |
| `config/almighty/policy.history/` | The previous versions of `policy.toml` (50 kept). |
| `config/almighty/token` | The token of the agent `gm`. |
| `config/almighty/agents/<name>.token` | One token per other agent. Tokens are 32 random bytes in hex; on Linux and macOS only the file's owner can read them. They are never printed or logged. |
| `config/almighty/oauth/` | Signed-in apps and their hashed refresh tokens. |
| `config/almighty/roles.json` | Roles given with `/almighty role`. |
| `config/almighty/notes/` | Your notes for every agent (`server:<name>`), Markdown. The game master writes them only when you ask. |
| `config/almighty/scripts/` | Scripts you approve to run by name; `approved.json` holds their hashes. |
| `<world>/almighty/rules.json` | Rules saved with the world. |
| `<world>/almighty/notes/` | World notes the agents write (`world:<name>`). |
| `<world>/almighty/changes/` | The change journal: every block the game master wrote, for undo. Kept for `journal.max_days` and up to `journal.max_mb`. |
| `logs/almighty/audit-<date>.jsonl` | One line per call with an effect and per refusal. |

Back up `config/almighty/` with the server; anyone who reads a token file controls the server.
