# `policy.toml`

English · [Русский](../ru/reference/policy.md)

Every table and key of `config/almighty/policy.toml`, the file that decides who may make the game master do what. It
is written with comments on first start. A change applies when the policy is read again: `/almighty reload`, or at
once when it is made through the game master. A file with a mistake is refused with the exact error, and the
previous policy stays. How these keys work together: [How permissions work](../admin/permissions.md).

## Top-level keys

| Key | Default | Description |
|---|---|---|
| `version` | `1` | The file's format version. A file from a newer Almighty is refused with the reason, and the previous policy stays. |
| `preset` | `"friends"` | What agents do unasked: `private`, `friends` or `public` ([Presets](../admin/permissions.md#presets)). |
| `owners` | `[]` | The owners' UUIDs. `/almighty owner add` and `remove` edit it. |
| `identity` | `"auto"` | Which players count as verified: `auto`, `mojang`, `proxy` or `offline` ([Verified players](../admin/permissions.md#verified-players)). |
| `timezone` | the machine's zone | A time zone such as `"Europe/Warsaw"`: dates the audit files and sets the times the server shows (`/almighty log`, `/almighty role`, role ends asked as a time of day). |

## `[agents.<name>]`

One table per agent. [Agents: ceiling and floor](../admin/permissions.md#agents-ceiling-and-floor) explains them.

| Key | Default | Description |
|---|---|---|
| `ceiling` | `"admin"`; `"owner"` for `gm` in the template | The most the agent may ever do, whoever asks: `guest`, `member`, `builder`, `admin` or `owner`. |
| `floor` | from the preset | What it may do unasked; never above the ceiling. |
| `profile` | `"full"` | Its MCP tools: `full`, or `compact` (a few short tools for small models). `?profile=` in the connection address overrides it. |
| `images` | `true` | `false` sends views as text only. `?images=` in the connection address overrides it. |
| `allow_from` | any address | Addresses or ranges its token works from, such as `["203.0.113.7", "10.0.0.0/8"]`. From anywhere else the token counts as a wrong token. |
| `deny` | `[]` | Capabilities or effect kinds refused through this agent for everyone below the owner, such as `["world.explosive"]`. |
| `[agents.<name>.grant]` | none | Rights given through this agent only, per role, such as `member = ["self.creative"]`. |
| `[agents.<name>.deny_in]` | none | Rights refused through it in a zone, such as `spawn = ["blocks"]`. |
| `[agents.<name>.minds.<mind>]` | none | Rights through one mind only: `until`, and `grant`, `deny`, `deny_in` as above. |
| `names`, `typo_names` | the default agent: "almighty", "алмайти"; typo names: "almighty" | What players call it in public chat; `typo_names` are also heard with one typo. |
| `display_name` | `"Almighty"` | What its lines start with: 2 to 24 letters, digits, spaces, `_`, `'` or `-`. |

## `[zones.<name>]`

One table per zone ([Zones](../admin/limits.md#zones)).

| Key | Default | Description |
|---|---|---|
| `dim` | `"overworld"` | The zone's dimension. |
| `from`, `to` | none | Opposite corners, `[x, y, z]`. |
| `deny` | `[]` | `build`, `area`, `bots`, `bots.admin`, `command`, or effect kinds refused inside for everyone below the owner. |
| `agent_may` | `[]` | `build`, `area`, `bots`, `bots.admin`, or effect kinds the agent may use inside on its own. |

## `[quotas]`

Per hour, below the owner ([Quotas](../admin/limits.md#quotas)).

| Key | Default | Description |
|---|---|---|
| `build_blocks` | `50000` | Blocks one player's requests may build. |
| `give_items` | `128` | Items one player may be given. |
| `summons` | `300` | Entities one player's requests may summon. |
| `calls_per_minute` | `1200` | Bridge calls per minute of each worker of an agent (0: no limit); more get 429. |
| `agent_calls_per_minute` | 20 × `calls_per_minute` | Calls per minute of all of an agent's workers together (0: no limit). |
| `bot_minutes` | `240` | Minutes per hour the bots an agent spawned below the owner may be online. |

## `[safety]`

| Key | Default | Description |
|---|---|---|
| `privacy_notice` | `true` | Tell each player once, on their first join (not bots), that an AI game master reads the public chat and acts on messages addressed to it. Turning it off counts as a grant when the game master proposes it. |
| `confirm_first` | `[]` | Effect kinds or methods the requesting player must confirm even when allowed ([Confirmations](../admin/permissions.md#confirmations)). |
| `ask_admin` | `[]` | Effect kinds or methods that may go to an admin when the player lacks the right. Empty: such requests are refused. |

## `[defaults]`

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
| `conversation_seconds` | `180` | After a player addressed the game master or it spoke to them, how long that player's chat is meant for it without its name. |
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
10 errors in a row or 200 script emits in 20 ticks (a second at full speed), a player has at most 3 questions waiting
(1000 in all), and the deny list (`forceload add`, far coordinates) holds for every agent; `stop` only goes through the
countdown and stays yours unless you lift it.

## Other files beside it

`config/almighty/` also holds tables the policy reads: `rights/*.json` (default roles of the permission nodes,
[Permission nodes](permission-nodes.md)), `effects/*.json` (effect tables for mods' commands), `profiles/` (your copies
of world profiles) and `kind-grants.json` (rights given to roles by answering an ask). Every file: [Files](files.md).
