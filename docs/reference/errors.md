# Errors and refusals

English · [Русский](../ru/reference/errors.md)

What agents get when the bridge refuses or fails a call, and what players are told when the game master cannot take
their message. What to do about other symptoms: [Troubleshooting](../help/troubleshooting.md).

## Status codes

A refused call answers `{"ok": false, "error": {"code": …, "message": …}}` on `/rpc`, or a tool error with the same
code and message on `/mcp`. The message says what happened in plain words and, for a refusal by policy, who can allow
it.

### 400 `bad_request`

**Meaning:** a parameter is missing or wrong; the message names it.

**What to do:** fix the call. Agents usually do it themselves.

### 401 `unauthorized`

**Meaning:** no valid token. On `/mcp` the answer says no key is needed and gives the command that adds the server.

**What to do:** sign the app in ([Connect an agent](../connect/README.md)); a script needs an agent token
(`/almighty agent add <name>`).

### 403 `policy`

**Meaning:** the caller lacks the right for this call: the message names the node or effect kind, what is allowed and
who can allow it.

**What to do:** ask whoever the message names, or change the rights ([How permissions
work](../admin/permissions.md)). Unasked, an agent acts at its floor (a member on a friends' server).

### 403 `denied`

**Meaning:** the call is on the list refused for every agent because it crashes or freezes servers
([What protects the server](../admin/safety.md#what-protects-the-server)).

**What to do:** run it yourself in the console if you mean it.

### 403 `not_allowed_from`

**Meaning:** the agent's `allow_from` in `policy.toml` does not list the address it called from.

**What to do:** add the address, or call from a listed one ([Hosting](../admin/hosting.md)).

### 403 `forbidden_origin`

**Meaning:** a web page called the bridge from an origin not in `bridge.allowed_origins`.

**What to do:** add the origin if you mean it; agents send no origin.

### 403 `ticket`

**Meaning:** the call acts for a player with a ticket that is unknown, expired (its line is too old) or made for
another agent. Tickets end with a server restart.

**What to do:** ask the player to repeat their request.

### 403 `for`

**Meaning:** a mind's call names in `for` someone who asked nothing in its current work. The message lists the people
whose requests it holds.

**What to do:** act for one of them; anyone else asks the game master themself or clicks a button it sends them.

### 403 `owner_only`

**Meaning:** a script below the owner uses `gm.sync`, which touches game objects directly.

**What to do:** reach the world through `gm.call` and `gm.command`, or have an owner approve the script
(`/almighty script approve <name>`) and run it by name.

### 404 `not_found`

**Meaning:** what the call names does not exist, or the caller may not read it (the two answer alike).

**What to do:** check the name.

### 405 `method_not_allowed`

**Meaning:** a request to `/rpc` that is not `POST`.

**What to do:** send `POST /rpc` with a JSON body ([Bridge API](../develop/bridge-api.md)).

### 409 `conflict`

**Meaning:** the call cannot run in the state things are in: the player it acts for is offline and it needs them,
or its idempotency `key` was already used for a different call.

**What to do:** the message says what needs the player (`@p`, a condition about them, their yes to a question).
Name the target, and the command runs while they are away; or wait for them to come back. For a used
`key`, use a new one for a new call.

### 409 `stopped`

**Meaning:** the scope the call acts in was stopped (`/gm stop`, `/almighty stop`, a mind closed): nothing more
happens in it.

**What to do:** start the work anew in an open scope.

### 409 `busy`

**Meaning:** another request, or another conversation of the game master, holds that place
(`consistency.hold_seconds`); the message says whose work is there.

**What to do:** wait, or work elsewhere.

### 413 `too_large`

**Meaning:** the request body is larger than the bridge takes.

**What to do:** send less in one call.

### 423 `paused`

**Meaning:** the agent is paused: it may only look and clean up.

**What to do:** `/almighty resume [agent]`.

### 429 `limit`, `rate`, `ask_limit`, `areas`, `jobs`, `locked_out`

**Meaning:** a limit is reached: a player's hourly quota or the profile's limits (`limit`), the agent's
`calls_per_minute` (`rate`), too many requests waiting for an owner or admin (`ask_limit`), too many areas
(`areas`) or jobs (`jobs`) for the agent, or the address is locked out after wrong tokens (`locked_out`). The
message names the number and when it frees.

**What to do:** wait as the message says, or raise the limit ([`policy.toml`](policy.md),
[Configuration](configuration.md)).

### 503 `busy`, `stopping`

**Meaning:** the bridge's queue is full (`bridge.call_queue` and the others), the server is stopping, or what the call
waits for off the tick (whose name it is, the place a teleport lands in) did not come in time. Nothing ran.

**What to do:** try again; on a busy server, raise the bridge's threads and queues.

### 504 `timeout`

**Meaning:** the server did not answer in time (a long tick, a stalled server).

**What to do:** try again; if it repeats, see [Performance](../admin/performance.md).

## Messages players see

### "Almighty is away right now; it will read your message when it is back."

The agent has not read the message within `feed.away_seconds`: neither the GM host nor your own app is running. The
message waits for it.

### "Almighty is paused by the server owner; it will read your message when it is back."

The agent is paused: `/almighty resume [agent]`.

### "Almighty takes requests here only from trusted players. An admin can give you access."

The player is below the agent's floor ([Who an agent hears](../admin/permissions.md#who-an-agent-hears)).

### "You have sent Almighty a lot of messages this hour; you can write again in N min."

The player used up `feed.gm_messages` (120 an hour by default; owners have no limit). The message does not reach the
agent.
