# Glossary

English · [Русский](../ru/reference/glossary.md)

The words these docs and the game use for Almighty, one line each, alphabetically. The Russian page fixes the Russian
word for each.

| Term | Meaning |
|---|---|
| agent | An app connected to the bridge with its own identity and token, approved by sign-in or made with `/almighty agent add`; the GM host is the agent `gm`. |
| audit log | `logs/almighty/audit-<date>.jsonl`: one line per call with an effect and per refusal, kept `audit.days`; `/almighty log` shows it. |
| bot | A player the game master spawns and drives on the server, marked `[bot]` in the tab list and chat. |
| box | The sandbox the GM host runs each mind in on Linux, where one can be built (the default `isolation = "box"`): only its own workspace, the network its rights allow, capped memory and disk. |
| bridge | The HTTP server inside the mod (port 25650, loopback by default) through which agents see and act; it serves MCP at `/mcp`. |
| ceiling | The most an agent may ever do, whoever asks (`ceiling` in `[agents.<name>]`). |
| change | What one call with effects did, numbered; undo reverts a change. |
| change journal | `<world>/almighty/changes/`: what the game master's changes wrote and what was there before, kept for undo. |
| client part | The Almighty jar on a player's own client, optional: voice and client programs. |
| client program | JavaScript the game master runs in the game of a player who has the client part, once or kept (`client/<name>`). |
| companion | A player's own mind, usually `companion-<name>`, opened by their first line to the game master; it acts with that player's rights. |
| effect kind | What a command does as the server reads it (`self.move`, `others.give`, `world.explosive` …); rights by effect and zones are set in kinds. |
| floor | What an agent may do unasked; never above its ceiling. |
| game master | The AI that plays on the server through Almighty: your agent app, or the GM host's minds. |
| GM host | The program beside the server that runs one Claude Code session for each mind. |
| job | World work that runs over many ticks within the tick budget (a build, an undo, a picture); `/almighty cancel` ends one. |
| land claim | Chunks a claim mod (Open Parties and Claims, FTB Chunks) gives a player; below the owner, builds keep to them. |
| mind | One game master conversation the server opens and the GM host runs: a player's companion, or a game's own mind. |
| norms | The house norms, `config/almighty/norms.md` (one world's own: `<world>/almighty/norms.md`): the owner's short rules for the game master, read beside every message addressed to it. |
| note | A text a mod or datapack ships under `data/<ns>/almighty/notes/` that tells the game master how something works. |
| owner | A player listed in `owners` in `policy.toml` by UUID, or the console; holds every right. |
| pause | `/almighty pause`: an agent may only look and clean up until `/almighty resume`. |
| preset | `private`, `friends` or `public` in `policy.toml`: what an agent does when nobody asked. |
| profile | The rules of play in `config/almighty/world.toml` (one world's own: `<world>/almighty/world.toml`; such as `survival-friends`): which effect kinds each role holds. |
| quota | How much one player's requests may take in an hour below the owner (`[quotas]`: blocks built, items given, summons). |
| receipt | The line a player gets after a request with an effect, with `[Undo]`. |
| role | Owner, admin, builder, member or guest; each holds everything below it. |
| rule | Conditions on a game event and actions (cancel, say, deliver to a mind, write a file, run a command), with or without a script. |
| scope | The tree of what each mind and agent runs (rules, jobs, bots, areas, forced chunks, client programs, other minds); a stop or undo of a scope covers all of it. |
| script | Groovy code an agent runs on a thread of its own, acting through the game master's methods; the owner's, or approved by the owner by name. |
| sign-in | How an agent app connects: the owner types the four-digit code from the app's browser page with `/almighty approve <code>`. |
| stop | `/gm stop`, `/almighty stop`: ends everything in a scope at once, and its fence refuses any further call in it. |
| stream | The server's event log: what players said to the game master, chat, game and server events; kept `streams.days`. |
| ticket | The handle of a player's message that an agent attaches to a call (`for`), so the call runs with that player's rights, never above the ceiling. |
| tick budget | The time per server tick that the game master's world work gets however busy the server is (`work.ms_per_tick`, 3 ms); between ticks it also uses the time the server would sleep. |
| undo | Reverting a change: only positions that still hold what it put there go back (`/gm undo`, `/almighty undo`). |
| verified player | A player whose identity the server trusts (`identity` in `policy.toml`): by default a Mojang account on an online-mode server. |
| worker | One parallel run on an agent's token, named by `X-Almighty-Worker`; call limits count per worker. |
| worker helper | The Almighty plugin's background subagent `worker`: a mind hands it long work that wants another model or effort; other long work goes to a fork, a background copy of the mind that knows the conversation. |
| zone | A box of the world in `policy.toml` (`[zones.<name>]`) where capabilities are refused, or the agent allowed more. |

See also: [Commands](commands.md) · [Configuration](configuration.md) · [`policy.toml`](policy.md) ·
[How permissions work](../admin/permissions.md)
