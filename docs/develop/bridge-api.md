# Bridge API

How your own code talks to Almighty: the bridge's two endpoints, how a client signs in or uses a token, and the limits
every call meets. The methods themselves are in [Methods](methods.md); the tools agents see are in
[Tools](../reference/tools.md).

## The bridge

On a dedicated server the mod starts an HTTP server on `bridge.host:bridge.port` (default `127.0.0.1:25650`;
[Configuration](../reference/configuration.md#configalmighty-commontoml)). It serves:

| Path | What it is |
|---|---|
| `/mcp` | MCP over Streamable HTTP, for agent apps |
| `/rpc` | Plain JSON calls, for scripts and your own programs |
| `/.well-known/oauth-protected-resource`, `/.well-known/oauth-authorization-server`, `/oauth/*` | Sign-in for agent apps |

Both endpoints accept only `POST` (anything else answers 405) and bodies up to 16 MB (larger: 413; `too_large` on
`/rpc`, a JSON-RPC error -32600 on `/mcp`). With `bridge.tls_cert` and `bridge.tls_key` set, the bridge speaks only
HTTPS; without them it starts only on loopback unless `bridge.allow_plain_http_off_loopback` is `true`
([Hosting](../admin/hosting.md)). A request with an `Origin` header is refused (403 `forbidden_origin`) unless the
origin is in `bridge.allowed_origins`.

Every call, from either endpoint, passes the same checks in one place: the deny list, pause, the permission gate, the
change journal and the audit log. The caller is the token's agent; nothing in the parameters can change who calls.

## `/mcp`

MCP served by the mod itself: an app that speaks Streamable HTTP connects to `http://<host>:<port>/mcp` with no
adapter.

- **Protocol versions:** `2026-07-28` and the earlier `2025-11-25`, `2025-06-18`, `2025-03-26` and `2024-11-05`. The
  endpoint keeps no sessions: there is no `GET` stream and nothing to `DELETE`.
- **Tools:** 15 tools ([Tools](../reference/tools.md)); each routes to one or more bridge methods
  ([Methods](methods.md)).
- **Query parameters** (any may be combined):

| Parameter | Effect |
|---|---|
| `?profile=compact` | 5 short tools for small local models (`status`, `events`, `view`, `act`, `file`); `full` is the default |
| `?images=false` | Views come back as text only, without pictures |
| `?worker=<name>` | Names the client's worker for the call rate, as the `X-Almighty-Worker` header does ([Workers](#workers)) |

An agent's defaults for the first two are `profile` and `images` under `[agents.<name>]` in `policy.toml`
([`policy.toml`](../reference/policy.md#agentsname)); the address overrides them.

A request without a valid token gets 401 with a `WWW-Authenticate` header that points the app to the sign-in, and a
JSON-RPC error whose message says no key is needed and gives the `claude mcp add` and `codex mcp add` commands for
this address.

## Sign-in

Agent apps sign in without a key: the mod is a small OAuth 2.1 authorization server on the bridge port.

- Authorization code with PKCE (`S256`), public clients only, refresh tokens rotated on each use.
- Clients register by dynamic client registration (`/oauth/register`) or identify with a client ID metadata document
  (an HTTPS URL as the client id).
- The authorization page shows a 4-digit code; the owner approves it in the console, or in game as a verified owner,
  with `/almighty approve <code> [name]` ([Commands](../reference/commands.md#almighty-approve)). At most 16 sign-ins
  wait at once, 2 per address and 2 per client.
- The approved app becomes an ordinary agent: its access token is that agent's token, and `/almighty revoke <name>`
  or `/almighty agent remove <name>` ends it.

The issuer and the addresses in the metadata are `bridge.public_url` when set, else the address the request reached.
How owners connect each app: [Connect an agent](../connect/README.md).

## Tokens for your own code

A script, a CI job or your own program uses an agent token instead of signing in:

```text
/almighty agent add <name>
```

typed in the server console writes a new token to `config/almighty/agents/<name>.token` (64 hex characters, readable
only by the server's user); it is never printed. `/almighty revoke <name>` replaces it, and the old one stops at once.
The default agent `gm` keeps its token in `config/almighty/token`. Send the token on every request:

```text
Authorization: Bearer <token>
```

Five failed authentications from one address within a minute lock that address out (429 `locked_out`) for 5 seconds,
doubling with each further lockout up to 5 minutes. To accept a token only from some addresses, set `allow_from` under
`[agents.<name>]` in `policy.toml` ([Scripts, CI and headless runs](../connect/headless.md)).

## `/rpc`

One call per request:

```sh
curl -s http://127.0.0.1:25650/rpc \
  -H "Authorization: Bearer $ALMIGHTY_TOKEN" \
  -d '{"method": "status", "params": {}}'
```

The answer is `{"ok": true, "result": …}` with status 200, or `{"ok": false, "error": {"code": …, "message": …}}`
with the HTTP status of the error. Some errors add fields to `error` (a refusal's details, such as the limit that was
reached). An unknown method answers 404 with the list of methods. An op of `build`, a step of `bot.act` and a delivery
or button of `say` refuse a field they do not take (400, naming it).

### Idempotency

A top-level `"key"` (a string of 1 to 128 characters) beside `method` makes a call with effects safe to retry: a repeat
of the same key by the same agent within 10 minutes gets the first call's result, waiting for it if it still runs,
instead of running again. The same key with a different call is refused (409). A call that failed forgets its key, so
a retry runs afresh. Read-only calls ignore the key.

```json
{"method": "command", "params": {"commands": ["time set day"]}, "key": "dawn-2026-12-08"}
```

### Calls made for a player

A call made for a player carries `for` in its params: the ticket from that player's addressed event (the `ticket`
field of a `player/<name>` event). The call then runs with that player's rights, capped by the agent's. A mind passes
the player's name instead. A ticket that is unknown, expired or made for another agent is refused (403 `ticket`).

### A summary for people

Any call may carry `summary`: the agent's own short words about the call (one line, at most 80 characters), shown in
quotes beside the server's own description of the call, for example when a person is asked to approve it. Text that
could pass for the server's own is dropped.

### The GM host

The [GM host](../install/gm-host.md) speaks its own `host.*` methods on `/rpc`; they serve only the host agent ([the
host protocol](https://github.com/zentixua/almighty/blob/main/contributing/architecture/minds.md#the-host-protocol)).

## Workers

One token may serve many workers, for example one per conversation. Each names itself with the header
`X-Almighty-Worker: <name>` (on `/mcp` also `?worker=<name>`): 1 to 64 letters, digits, `.`, `_`, `:` or `-`
(anything else: 400). The name only keys the call rate and the job limits; calls without one share the agent's default
worker.

Best practice for many workers is still one `events` poll in a dispatcher that hands events out.

## Limits

### Call rate

`[quotas]` in `policy.toml` ([`policy.toml`](../reference/policy.md#quotas)):

| Key | Default | Limit |
|---|---|---|
| `calls_per_minute` | `1200` | Calls of one worker of an agent in any 60 seconds |
| `agent_calls_per_minute` | 20 × `calls_per_minute` | Calls of all the agent's workers together |

Past either the call gets 429 `rate`, and the message says how many seconds to wait. Refused calls are not counted. A
standing `events` poll (with `wait` above 0 and the newest `after`, so it waits for something new) is not counted; one
that returns at once is. The host protocol (`host.*`) and cleaning up (`cancel`, `area.release`, `rule.remove`,
`bot.remove`) count only toward `agent_calls_per_minute`. Calls from inside the server are never limited.

### Thread pools

The bridge serves calls from three separate pools, so standing polls never hold back a build:

| Pool | Methods | Threads | Queue | Keys |
|---|---|---|---|---|
| Calls | everything else | 8 | 64 | `bridge.call_threads`, `bridge.call_queue` |
| Waits | `command`, `function`, `script`, `build`, `picture`, `undo`, `blocks`, `map`, `look`, `see`, `history`, `job`, `area.prepare`, `bot.act`, `bot.spawn`, `pending`, `client`, `client.run` | 64 | 64 | `bridge.wait_threads`, `bridge.wait_queue` |
| Polls | `events`, `host.poll` | 128 | 128 | `bridge.poll_threads`, `bridge.poll_queue` |

A full queue answers 503 `busy` at once, without running the call: retry shortly. While the server stops, queued
calls answer 503 `stopping`. The bridge waits 60 seconds for a method's answer; a stalled server answers 504
`timeout`. Long methods accept `wait` (seconds, default 30, at most 50; `events` default 0) and answer with the running
job when it has not finished: follow it with `job {id, wait}`, or read its end as a `job` event on the
stream `system` (a mind gets it as a note). `status {detail: ["bridge"]}` shows each pool's load
and its 503, 504 and 429 counts since start.

### Jobs

Jobs waiting or running (builds, views, scripts, area preparation) are bounded per worker (32) and per agent (256);
past either, the call gets 429 `jobs`.

## Errors

Every refusal and failure, with what to do about it: [Errors and refusals](../reference/errors.md).

## See also

- [Methods](methods.md)
- [Command line](cli.md)
- [Tools](../reference/tools.md)
- [Scripts, CI and headless runs](../connect/headless.md)
- [Errors and refusals](../reference/errors.md)
