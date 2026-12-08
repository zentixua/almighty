# Many players at once

English · [Русский](../ru/guide/many-players.md)

One agent session ([Game master mode](game-master.md)) answers one message at a time: fine for a few friends, slow
when ten people talk to it at once. For more, run the **GM host** (`mcp/gm/host` in this repository): it runs one
Claude Code session per mind the server opens, by default one companion per person who talks to the game master, so
players are answered in parallel. The server decides who hears each line, rights, what is running and what is
kept; nothing is lost when the host restarts: the server hands every line that was not answered back to it.

## What you need

- The server with Almighty (the bridge on, `config/almighty/token` written at first start).
- A machine for the host: the server's own or another one that reaches the bridge ([Hosting](../admin/hosting.md)).
  Linux (boxes need Linux; on macOS the host runs without boxes, with `isolation = "none"`),
  [Node.js](https://nodejs.org) 22.12 or newer.
- Claude credentials: API credits or a Claude subscription (below).

```sh
git clone https://github.com/zentixua/almighty && cd almighty/mcp/gm/host
npm ci && npm run build
cp host.example.toml host.toml                     # set token_file; budget_usd_per_hour
export ANTHROPIC_API_KEY=…                          # or CLAUDE_CODE_OAUTH_TOKEN=… (a subscription)
node dist/src/main.js --config host.toml --check   # bridge, base instruction, plugin, credentials; no model call
node dist/src/main.js --config host.toml
```

Each mind runs in a box of its own (Linux; bubblewrap, socat and ripgrep, installable without root; user namespaces,
which the machine's admin turns on if they are off; `--check` names anything missing and its fix): [Your app's own
tools](security.md#your-apps-own-tools), the host's README "The box". `mcp/gm/host/almighty-gm-host.service` is a
systemd unit to keep it running, hardened by default: its own user, no access to the server's files or home directories.
Players talk to the game master the usual way: `/gm <text>`, its name in chat, or a conversation. `/gm stop` stops
everything the game master runs for that player at once: the host interrupts the mind and its background helpers.

A game may ask players to join with a button. Clicking it is the player's consent: for an hour by default, the game
may do to them what they allowed (move them, set their game mode), inside the game's zone, and never more than they
may do to themselves. The server tells them in its own words what they allowed. `/gm leave <game>` (or `/gm leave`
for every game) ends it at once; the game goes on for the others.

Each line a player says to the game master goes to exactly one place. By default that is their own companion
(`companion-<name>`, opened on their first line by the owner's default route, the rule file
`config/almighty/rules/default-route.json`); a game may take a player's lines while it runs (a judge in a duel, a host
of a raid). Joining a game by its button lets that game hear your lines until you leave; without your join only an
admin's game may take them. `/gm who` shows which rules take your lines, with a [Take back] button for each: your lines
go past that rule from then on (other players' stay as they are). `/gm leave <game>` also ends that game's hold on your
lines. When nothing can take a line (the owner turned the default route off, or the game master's host is not connected)
the server says so instead of staying silent.

## Who pays: API credits or a subscription

The host's minds are Claude Code processes and sign in exactly as Claude Code does for the user the host runs as.
You choose:

| Pay with | Do this |
|---|---|
| API credits ([Claude Console](https://platform.claude.com)) | Create a key; set `ANTHROPIC_API_KEY` |
| Your Claude subscription (Pro, Max, Team, Enterprise) | `claude login` as the user the host runs as, or `claude setup-token` once (it prints a one-year token) and set `CLAUDE_CODE_OAUTH_TOKEN` (needed for the systemd unit, which has no login of its own) |
| Amazon Bedrock, Google Vertex AI, Microsoft Foundry | Claude Code's own variables, such as `CLAUDE_CODE_USE_BEDROCK=1` |

An API key in the environment wins over a subscription. `--check` and the host's first log line say which credential
the minds will use. A subscription has its own usage limits and terms; API credits suit a server whose players are
not your friends.

## Host size

Each live mind is one Claude Code process of about 200–250 MB in its box (about 100 MB more). `max_live` (default 8)
caps how many live at once: past it, the mind that was idle longest is parked and resumes its session on its next line
(a few seconds more for that reply); when every live mind is busy, a new one waits and the player sees their place in
line. So:

- **Memory ≈ 350 MB × players who talk at once, plus 0.5 GB** (each box adds about 100 MB to its Claude Code, plus
  what its work uses, up to `[workspace] mem_mb`). Set `max_live` to that number of players.
- **The Minecraft server**: keep it on its own cores (`CPUAffinity=` in the unit, or `taskset`), so the GM never
  takes its CPU. The minds are first for the out-of-memory killer, never the server.

Measured on the host's prototype (4 cores, 15 GB, the server on 2 cores): 10 players talking for 20 minutes, three
runs of 170 lines each: no line lost or answered to the wrong player, nothing leaked between players, chat replies at
p50 1.8–2.0 s, the server's tick p50 6–8 ms.

## Budget

Measured cost with Opus 5.5 at low effort and Sonnet 5.5 helpers (helpers now default to Opus, which costs more):
about **$4 for 10 players talking for 20 minutes**, i.e. about **$1.20 per hour of a player actively talking**.
Quiet players and an empty server cost nothing.

`budget_usd_per_hour` (US dollars over the last hour, `0` = none) caps the spend of every mind together: once
reached, no new turn starts, background helpers are stopped and players are told the game master has used its budget
for now; their lines wait and go in once the last hour's spend is below the cap. A restart does not reset it.

## Models

A mind's model comes from the server (`mind open {model}`; the owner's default route for companions), mapped by
`[models]` in `host.toml` (Opus, Sonnet or Haiku 5.5); `default_model` (Opus) and `effort` (low) apply where the server
names none. Long work goes to a background `worker` helper (Opus at medium effort), so the conversation stays free to
answer.

All settings: [the host's README](../../mcp/gm/host/README.md).
