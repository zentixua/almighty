# Methods

Every method the bridge serves on `/rpc`, with its parameters, what it returns, the MCP tool that reaches it and the
permission node it needs. How to call them: [Bridge API](bridge-api.md). Agents see the same methods through 15 tools,
described in full in [Tools](../reference/tools.md); where a method has a tool, that page explains each parameter.

Notation: `?` marks an optional parameter; `a | b` means one of them. Positions are `[x, y, z]`, map corners `[x, z]`.
A parameter has the same name in the tool, in `gm.call` and here. A parameter a method does not take, or one it needs
and did not get, is a 400 that names what it got and what it takes. Every method that reads or changes a place accepts
`dimension` (`minecraft:overworld` by default). Every call may carry `for` and `summary` ([Bridge
API](bridge-api.md#rpc)).

The **Node** column names the permission node `almighty.<node>` the call needs ([Permission
nodes](../reference/permission-nodes.md)); the rights table decides the rest (zones, quotas, effect kinds). A mind
needs no node to end what is its own (`cancel`, `rule.remove`, `bot.remove`, `area.release`, `mind.close` of a mind it
opened), and only `observe.self` to look at the player it works for (`player`, `see`), whoever's words it acts on.

## Waiting for long work

Methods that start a job (`build`, `undo`, `map`, `look`, `see`, `script`, `bot.act`, `area.prepare`) take `wait`:
seconds to wait for the result (default 30, at most 50; `area.prepare` default 0). If the job has not finished, the
answer is the job's description; follow it with `job {id, wait}`. A view's picture comes back once, as `png_base64`.

## The world

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `status` | `detail?` (true, or a list of sections), `rows?` (the rights table's rows behind the answer) and `kind?` (one effect kind's) | Players online, tick rate and lag, your jobs, who you are and whose rights you carry; more with `detail` | `status` | `observe.world` |
| `players` | none | Every player online | /rpc only | `observe.players` |
| `player` | `player` | One player: position, health, game mode, inventory, effects | `status {player}` | `observe.players` (`observe.self` for the requester) |
| `entities` | `center` + `radius?` \| `from` + `to` (neither: everywhere), `type?` (an id, a `#tag`, `ship`), `where?`, `fields?`, `limit?` (50, up to 500), `wait?` | Entities and Sable's ships chosen by any field, nearest first, with counts by type; much to read becomes a job | `entities` | `observe.world` (other players are left out without `observe.players`; `type` player, `data` and a `where` on `vehicle`, `passengers`, `owner` or `team` need it) |
| `blocks` | `from`, `to`, `properties?` (true), `find?` (block ids, `#tags`, states), `contents?` (what containers and signs hold), `with?` (`{from, dimension?}` or `{template, rotation?, mirror?}`, then without `to`: only the differences), `wait?` | A box as text in the layer format `build` takes; with `find`, or when it is too large for text, how many blocks of each kind and, with `find`, where, as a job | `view {kind: "blocks"}` | `observe.world` |
| `map` | `center` + `size?` (128) \| `from` + `to`, `below?`, `image?`, `wait?` | A top-down map job | `view {kind: "map"}` | `observe.world` |
| `look` | `from`, `to`, `direction` (the side you look from), `image?`, `wait?` | A side view of a box, as a job | `view {kind: "look"}` | `observe.world` |
| `see` | `who` (a name or UUID) \| `eye` + `yaw` + `pitch`, `image?`, `width?`, `height?`, `fov?`, `distance?`, `radius?`, `sounds_ticks?` (100: how far back a bot's hearing goes), `wait?` | What a player, bot or free camera sees, as a job | `view {kind: "eye"}` | `observe.world` (`observe.players` for another player) |
| `history` | `from`, `to`, `since` (seconds back) or `page`, `until?`, `by?` (a player, or `@cause`), `dimension?` | Who changed what in a box, from the installed logging mod, newest first; `incomplete` while that mod is still writing many rows; 503 without one | `view {kind: "history"}` | `observe.self` for the requester's own and their claim's, else `observe.players` |

## Acting

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `command` | `commands` (1 to 100), `pos?`, `override?` | Per command: `ok`, `result`, `output`, errors; `partly` when it failed for its last target and worked for another; `pieces`, `from`, `to` of a `place jigsaw` or `place structure`, which is built off the tick; `held_server_ms` when it held the server thread for a tick or longer at a stretch; `job` of a line that still goes on after 30 s | `command {commands}` | `command` |
| `function` | `lines`, `args?` (macro values), `pos?`, `override?`, `wait?` (20, at most 20) | `ok`, `results` as `command`'s, per line; `returned` for a `return` that ended it (`ok`, `result`, `line`, `ran_lines`); `stopped` for a line refused (`ran_lines`, `line`, `error`); the job when it still runs after `wait` | `command {lines}` | `command` |
| `build` | `ops`, `override?`, `wait?` | The build job; `saved` (`template`, `origin`) for its `save` operations | `build {ops}` | `build` |
| `picture` | `picture` (a file under `media/`), `wide?` (1) | `maps` (the ids of the maps that show it, row by row from the top left; the same picture at the same `wide` gives the same ones), `wide`, `high`, and `png_base64`, as it looks on them. Undo leaves maps | `file {action: "maps"}` | `build` |
| `undo` | `change` (a change id, or `"latest"` with `for`) \| `history` (`{from, to, since, until?, by?, dimension?}`: roll back what the logging mod recorded; it waits until that mod has written its rows, 409 after 30 s; `override?`), `wait?` | The revert (its job, or what was reverted); for `history` the rollback's job | `build {undo_change}`, `build {undo_history}` | `build` (`history`, and others' changes: `undo.any`) |
| `say` | `deliveries`: 1 to 32 of `{to, text \| component, style?, as?, buttons?}`, and `pass?` (a mind: ids of lines it was handed that were for somebody else; alone, `deliveries` is left out) | The outcome of each delivery. `passed` for `pass`; 400 when such a line called the game master | `say` | `speak.all` (`speak.reply` for a private reply to the requester) |
| `script` | `code` \| `path` and `version` \| `name`, `args?`, `wait?`, `timeout_s?`, `sync_ms?` | `ok`, `value` or `error` and `line`, `output`, `ms`, `calls`, `change`; or the running job | `script` | `engine` (`scripts.run` with `name`) |
| `pack` | `action`: `add` (`name`, `files`: path to text, `{file: "media/<name>"}`, `{url}` or `{base64}` \| `zip_base64`, `keep?`: add to the pack of that name, a null file taken out, `players?`, `required?`, `prompt?`), `remove` (`name`), `read` (`name`), `list` | The packs; `add` with `problems` when clients could not show something; `read` with the text files, others by size | `file {path: "packs/<name>"}` | `packs` (`packs.required`; `observe.world` to list; `web` too for a `{url}`) |
| `client` | `action`: `write` (`name`, and any of `players`: `"all"` \| names, `code`, `data`: merged into the live data, with `code` it replaces it; a new program without `players` is the requester's), `read`, `history`, `undo`, `remove`, `purge` (`name`), `list` | `write` and `undo`: `running`, `notes` when there are any (`player`, `note`: keys the program does not hear there, as they are the player's own), `failed` (`player`, `reason`), `without` (players with no client part), `held` when it is on no client now | `file {path: "client/<name>"}` | `client` (`client.self` for the requester's own client alone; for a program made for someone else `undo.any` to change, `client` to read; `knowledge` to list) |
| `client.run` | `on` (a player), `code` \| `path` and `version`, `args?`, `wait?` (35, at most 35) | `value` or `error`, with `log` for its console lines | `script {on, code}` | `client` (`client.self` for the requester's own) |

`override` is for the owner's own work only: write in a box another request holds. Scripts:
[Scripts and rules](scripts.md).

## Jobs and areas

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `jobs` | `detail?` | Running jobs and the latest finished ones; of another's, how it goes and ended, not what its script or commands returned and printed | `job` | `observe.world` |
| `job` | `id`, `wait?` (0), `detail?` | One job (the last 50 are kept); of another's, as `jobs` tells it | `job {id}` | `observe.world` |
| `cancel` | `id` | The stopped job; what is done stays | `job {id, cancel: true}` | `build` |
| `area.prepare` | `from`, `to` (`[x, z]`), `ttl_seconds?` (300, up to 3600; 0 until released, counting against `work.max_chunks`; one unused for 5 minutes may give way when that is reached), `wait?` (0) | The area and its state | `area {action: "prepare"}` | `area` |
| `area.release` | `id` | `released` | `area {action: "release"}` | `area` |
| `areas` | none | Prepared areas | `area {action: "list"}` | `observe.world` |

## Bots

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `bots` | none | Every bot | `bot {action: "list"}` | `observe.world` |
| `bot` | `name`, `after?` | One bot's state and the mail after that number | `bot {action: "state"}` | `observe.world` |
| `bot.spawn` | `name`, `pos?`, `yaw?`, `pitch?`, `gamemode?`, `skin?`, `marker?`, `auto_respawn?` | The bot | `bot {action: "spawn"}` | `bots` (`bots.admin` for creative, spectator, a skin or no marker) |
| `bot.remove` | `name` | `removed` | `bot {action: "remove"}` | `bots` (`undo.any` for a bot made for someone else) |
| `bot.act` | `name`, `actions`, `replace?`, `wait?` | The program's result, or its job | `bot {action: "act"}` | `bots` (`bots.admin` with a mod's `payload` step) |

How bots move and see: [Tools: bot](../reference/tools.md#bot).

## Events and rules

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `events` | `streams?` (1 to 64 names or patterns; default `player/*`, `chat`, `game/*`; a kind that does not exist is a 400), `where?` ([conditions](scripts.md#when) on an event's fields as you may see it; `next` passes the others too, so keep a cursor for each filter, and such a read never counts as having picked a player's line up), `after?` (without it, the latest `limit` events; 0, from the start of the log), `wait?` (0, up to 50), `limit?` (100, up to 1000) | `events` and `next`, the cursor for the next read; without `after` also `earlier`, how many older events were left out, and `earlier_lines_after`, the cursor to read the first line to the game master among them | `events` | `knowledge` |
| `rule.add` | `on`, `when?`, `then?`, `files?`, `name?`, `claim?`, `priority?`, `every?`, `limit?`, `missed?`, `budget_ms?`, `persist?`, `ttl_hours?`, `paused?` | The rule, `kept`: how long it lasts, and `note?`: fields in `when` that its event, clock or files never have, or that no event of its stream had so far | `rule {action: "add"}` | `rules` (`rules.timer` for a mind's own timer, `engine` with a script, `rules.server` with `persist: "server"`) |
| `rule.set` | `name`, and any of `on`, `when`, `then`, `files`, `claim`, `priority`, `every`, `limit`, `missed`, `budget_ms`, `persist`, `ttl_hours`, `paused` | The rule. The fields given are changed (`null` takes one away); the rest, its count and its lifetime stay ([Changing a rule](scripts.md#changing-a-rule)) | `rule {action: "set"}` | `rules` (`engine` with a script, `rules.server` with `persist: "server"`) |
| `rule.remove` | `id` \| `name` | What was removed | `rule {action: "remove"}` | `rules` |
| `rules` | `query?`, `detail?` | Your rules and every rule that claims people's lines | `rule {action: "list"}` | `observe.world` |
| `event.types` | `query`, `limit?` (50, up to 500) | `{matched, types}`: loader event names for `on`, and how many match | `rule {action: "types"}` | `knowledge` |

Rules in full: [Scripts and rules](scripts.md#rules).

## Files and rights

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `file` | `action`: `read`, `write`, `append`, `edit`, `list`, `search`, `history`, `undo`, `purge`; `path?`, `text?`, `set?`, `old?`, `base?`, `readers?`, `writers?`, `subject?`, `query?`, `offset?`, `size?`; under `media/` (pictures and data by name) `text` is also `{url}` or `{base64}` | The file, listing or result; under `logs/` a part (`text`, `offset`, `next_offset`, `bytes`: offsets count bytes, no `offset` reads the end); a write under `media/` with `kind`, `bytes` and a picture's `width` and `height`; a read there with `png_base64` (its longer side `size` pixels, 1008 unless given, 0 for none), or with the text itself and its line in `file` | `file` | `knowledge`; `files.write` to write, append, edit, undo or purge; `web` too for a `{url}`; `policy` for the owner's tables; `logs` for the server's log, `audit` for `logs/almighty/` |
| `role` | `player`, `role` (`guest`, `member`, `builder`, `admin` or `clear`), `duration?` \| `until?` | The new role; `holds`: the role the player acts with now (absent until a permission plugin has answered for them), and `note` when it is another one | `file {path: "rights/roles/<player>"}` | `policy` |
| `grant` | `kind` (an effect kind), `role` (`member`, `builder`, `admin`, or `clear` to end it sooner), `until?` \| `duration?` \| `always?` | The grant | `file {path: "rights/lifts/<kind>"}` | `policy` |
| `rights` | `player?` \| `given?` (`roles`, `lifts`, `all`), `kind?` | `rights`: each `who`, `what`, `where`, `how_much`, `until`, `by`, `source`, and `end`, the path that ends it sooner; of a `player` every right they have, else what was given and still holds | `file {action: "read", path: "rights/roles/<player>"}` | `knowledge` for one's own; `observe.players` for others |

## Scopes and minds

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `scopes` | `name?`, `select?` | Your scopes and what runs in them; with `select`, the changes an undo of it would take: `count`, the newest 100 in `changes`, `open`, `undecided` (the newest 100 of each, the number in `open_count`, `undecided_count` when there are more), and `select` with the time fixed (`between`), for that undo | `scope {action: "list"}` | `knowledge` (`observe.world` for `select`) |
| `scope.open` | `name`, `budget_usd?` | The scope | `scope {action: "open"}` | `knowledge` (`undo.any` for the budget of a running scope made for someone else) |
| `scope.use` | `name` | The scope your calls now act in | `scope {action: "use"}` | `knowledge` |
| `scope.pause`, `scope.resume`, `scope.stop` | `name` | What was paused, resumed or stopped | `scope {action: …}` | `knowledge` (`undo.any` for work made for someone else) |
| `scope.undo` | `name?` (needed without `select`), `select?` `{from, to, dimension, since, until, between, where}` | What was reverted, and `open`, `undecided`: changes left because they are still being written or nobody can tell whether they are meant | `scope {action: "undo"}` | `build` |
| `minds` | none | Minds you opened (every mind with `undo.any`) | `mind {action: "list"}` | `knowledge` |
| `mind.open` | `name`, `brief`, `model?`, `effort?`, `drop?`, `budget_usd?`, `ttl_hours?`, `delivery?`, `batch_s?` | The mind | `mind {action: "open"}` | `minds` |
| `mind.set` | `name`, and any of `mind.open`'s | The mind | `mind {action: "set"}` | `minds` |
| `mind.close` | `name` | `closed` and what stopped with it | `mind {action: "close"}` | `minds` |

Minds need the [GM host](../install/gm-host.md). The `host.*` methods (`host.poll`, `host.minds`, `host.session`,
`host.ack`, `host.report`, `host.stopped`, `host.limit`) serve only the GM host's own agent ([the host
protocol](https://github.com/zentixua/almighty/blob/main/contributing/architecture/minds.md#the-host-protocol)).

## The owner's view

| Method | Parameters | Returns | Tool | Node |
|---|---|---|---|---|
| `changes` | `limit?` (20, up to 200), `mine?` | Journal changes, newest first; `mine`: those made for this call's player, or the agent's own | /rpc only | `observe.world` |
| `audit` | `limit?` (50, up to 1000), `agent?`, `method?` | Audit log entries | /rpc only | `audit` |
| `pending` | `id`, `wait?` (0) | A call waiting for a person's answer: its state, and its result once decided | /rpc only | `observe.world` |
| `asked` | `id?` | `asked`: the questions waiting for a person's yes, each `id`, `state`, `kind`, `call`, `shown`, `requester`, `waits_for`, `until`; with an `id` that one, whatever became of it | `file {action: "list" \| "read", path: "rights/asked/<id>"}` | `knowledge`: one's own and those one may decide; the owner all |
| `withdraw` | `id` | The question, `withdrawn`: nobody can answer it any more; 409 when it ended or somebody else asked the same | `file {path: "rights/asked/<id>", text: ""}` | `knowledge`, for whoever asked it |
| `refused` | `limit?` (20, up to 200) | `refused`: the last calls, messages and clicks refused by a right or a limit, each `time`, `player`, `mind`, `method`, `params`, `why` | `file {action: "list", path: "rights/refused/"}` | `knowledge` for one's own; `audit` for all |

A call that a person must approve first answers with a pending `id`; `pending {id, wait}` follows it.

A script reaches the /rpc-only methods too: `gm.call('changes')` ([Scripts and rules](scripts.md#a-scripts-api)).

## See also

- [Bridge API](bridge-api.md)
- [Tools](../reference/tools.md)
- [Command line](cli.md)
- [Permission nodes](../reference/permission-nodes.md)
- [Errors and refusals](../reference/errors.md)
