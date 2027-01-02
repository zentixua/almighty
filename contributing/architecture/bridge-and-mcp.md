# Bridge, MCP and sign-in

The HTTP bridge, its lanes and agents, TLS, keyless OAuth sign-in and the MCP endpoint.

- `mcp/`: the MCP endpoint (`McpEndpoint`), both protocol eras (`McpProtocol`), tool definitions and routing (`Tools`).

- `mcp/signin/`: keyless sign-in, the mod as a minimal OAuth 2.1 server on the bridge port (`/.well-known/*`,
  `/oauth/register|authorize|status|token`): PKCE S256, public clients, DCR and Client ID Metadata Documents (Codex
  `https://chatgpt.com/oauth/codex/client.json`, Claude Code `https://claude.ai/oauth/claude-code-client-metadata`;
  `ClientMetadata` fetches HTTPS only, no private addresses, 16 KB, 5 s), RFC 9207 `iss`, refresh rotation. Consent:
  the login page shows a 4-digit code; the owner types `/almighty approve <code> [name]` (console or a verified
  policy owner, as `agent add`; while policy.toml lists no owner, a verified level-4 operator typing it becomes the first
  owner, `SignInCommand.claimFirstOwner`; the console may add `owner <player>` to make that player an owner too); notices never show the code; at most 16 waiting, 2 per address and 2 per client. An approved client becomes an ordinary agent (its access token is the
  agent's token, `config/almighty/agents/<name>.token`); sign-in only ever rotates agents it created. State:
  `config/almighty/oauth/` (clients, hashed refresh tokens). `/almighty connect`: address, per-product lines and
  secret-free links (`mcp/Connect`). The issuer is `bridge.public_url` or the request's loopback/bridge host.
  `/almighty approve <code> <name> owner` (`OwnerApp`): the owner's own app, `[agents.<name>] ceiling = "owner"` added
  to `policy.toml` (validated, then `Policies.reload`); without it the gate's default ceiling applies (`admin`), except
  at first setup: while `policy.toml` lists no owner and no owner app but `gm` (`SignInCommand.firstApp`), the plain
  `/almighty approve <code>` (the console, or the first owner typing it) grants the owner ceiling and says so
  (`SignInCommand.rights`; an agent the file lists keeps its ceiling), so the page's own command makes the app hear
  players (lead's N1); later plain approvals keep the default.

- TLS (`bridge/Tls`): with `bridge.tls_cert` + `bridge.tls_key` (owner's PEM chain and PKCS#8 key, JDK only) the bridge
  is HTTPS only; sign-in and `/almighty connect` then use https. A non-loopback bind without TLS is refused (plan 7.2,
  `Tls.plainRefusal`: the bridge does not start, the log names the fix) unless the owner sets
  `bridge.allow_plain_http_off_loopback = true` (a container's private address). No self-signed generation (the JDK
  has no public certificate builder): owners put a reverse proxy or tunnel in front, or bring a certificate.
  `bridge.integrated` (on by default) starts the bridge on single-player/LAN worlds, loopback only. While `bridge.port` is its default and taken,
  the next free port is used (`BridgeStart.open`): a second server of one machine, a world beside a home server.

- `bridge/`: Java's own HTTP (`com.sun.net.httpserver`), with `sun.net.httpserver.nodelay` set (on Java 21 each answer
  otherwise waits 40 ms for the client's acknowledgement; the JDK reads it once, so another mod's earlier server keeps the
  wait): `POST /rpc` `{"method", "params"}` → `{"ok": true, "result"}`
  or `{"ok": false, "error": {code, message}}`. Threads: a 4-thread accept pool checks the request and hands it to one
  of three bounded pools (`bridge/Lanes`, `Methods.LANES`; VISION V21, E1): calls (8 threads; every pool's threads and queue are owner defaults in `[bridge]`, E8.5), waits for jobs and answers
  (64: `command` (its searches and settled settings), `build`, `picture`, `map`, `look`, `see`, `undo`, `area.prepare`, `bot.act`, `bot.spawn`, `job`, `pending`)
  and parked polls (128: `events`, `host.poll`), so standing polls never starve a build's wait (`BridgeTest.pollersCannotStarveJobWaits`);
  threads start on demand; a full queue (64; feed polls 128, so an event re-sending every standing poll at once fits) → 503 `busy`; jobs waiting or running are bounded per share (32, `Jobs.MAX_PER_SCOPE`) and per agent (256); `status` has `bridge` (`Bridge.saturation`: per pool
  busy, queued, and 503/504/429 since start); at stop, queued requests are answered 503 `stopping` without running
  (stop runs on the server thread). The call rate and the
  job bound count per `Caller.share`: the scope a call acts in (a mind's host stamps each subagent's calls with a scope
  of its own; game 08.12: one looping worker's script starved its siblings and its own `job cancel`), a mind's own calls
  by `mind:<name>`, an agent's that name none together; cleanup (`Methods.Trait.CLEANS`) and the
  GM host's `host.*` count only under the agent's ceiling (#743).
  Agents (`Agents`): one bearer token per agent; `gm` is `config/almighty/token`, others
  `config/almighty/agents/<name>.token` (32 bytes in hex, permissions 600; never logged or printed), compared in
  constant time; `/almighty agent add|remove`, `revoke` (rotate), `reload`, `agents` (presence). A present `Origin`
  header must be in `bridge.allowed_origins` (403; browsers, DNS rebinding); 5 wrong tokens in a minute lock
  the address out (429) for 5 s, doubling to 5 min (a request without a token is never counted or locked out: its 401 leads an app to the sign-in; the
  lockout stays because an owner may write a token of their own). `Caller` (agent, address) comes from the request, never from
  parameters; every transport calls `Dispatch.invoke` (the one choke point for the gate, deny list and audit); other
  endpoints mount with `Bridge.context` and authenticate with `Bridge.authenticate`. The bridge waits 60 s for a
  method's response (stalled server thread → 504).

## Methods

`status`, `players`, `player {player}`, `entities {center+radius | from/to, type, where, fields, limit}` (`world/EntityList` over `EntityFields`, ships of Sable among them: chosen by a `query/Condition`, much to read as a job),
`command {commands, pos?, dimension?}`, `function {lines, args?, pos?, wait? ≤20}`, `say {deliveries: [{to, text | component, style?, as?, buttons?}]}`,
`map {center+size | from/to [x,z], below?, image?}`, `look {from, to, direction, image?}`, `blocks {from, to, properties?}`,
`build {ops, override?}`, `jobs`, `job {id, wait?}`, `cancel {id}`, `area.prepare {from, to [x,z], ttl_seconds?, wait?}`,
`area.release {id}`, `areas`, `events {streams?, after? (without it the latest), wait? ≤50, limit? ≤1000}`,
`client.run {on, code | path+version, args?, wait? ≤35}`, `script {code | path+version | name, args?, wait? ≤50, timeout_s?, sync_ms? ≤1000}` → its job, ended `{ok, value | error+line, output, ms, calls, change}` or running `{id, state, calls, output}`,
`rule.add {on, script? | when?+then?, files?, name?, every?, limit?, priority?, budget_ms?, persist? (true | "server" | false), ttl_hours?, claim?, missed?}` → the rule and `kept` (`file` is set only by `RuleFiles`; a call's is dropped), `rule.remove {id | name}`,
`rules {query?, detail?}`, `event.types {query, limit?}`, `bots`, `bot {name, after?}`,
`bot.spawn {name, pos?, dimension?, yaw?, pitch?, gamemode?, skin? (account name | {value, signature}), marker?, auto_respawn?}`,
`bot.remove {name}`, `bot.act {name, actions, replace? (the same requester's programs only, G88), wait?}`,
`see {who | eye+yaw+pitch, image? (yes), width?, height?, fov?, distance?, radius?, sounds_ticks?}`,
`history {from, to, since | page, until?, by? (a player | @cause), dimension?}` (503 without a logging mod),
`audit {limit?, agent?, method?}`, `pending {id, wait?}`,
`changes {limit?}`, `undo {change | history: {from, to, since, until?, by?, dimension?}}`, `file {action: read|write|append|edit|list|search|history|undo|purge, path?, text?, set?, old?, base?, readers?, writers?, subject?, query?, offset?}` (the file tree, [documents](documents.md#the-file-tree)),
`role {player, role (guest|member|builder|admin|clear), duration? | until? ("HH:MM", the policy's timezone)}`,
`grant {kind, role (member|builder|admin), until? ("HH:MM" | "tonight") | duration? | always?}`,
`mind.open {name, brief, model?, effort?, drop?, budget_usd?, ttl_hours?, delivery?, batch_s?}`, `mind.set {name, …}`,
`mind.close {name}`, `minds`, `scope.open`, `scope.use`, `scope.pause`, `scope.resume`, `scope.stop`, `scope.undo`
([scopes](scopes.md)), and the host protocol for the host agent only ([minds](minds.md)): `host.poll {after?, wait? ≤55}`,
`host.minds`, `host.session {mind, session_id}`, `host.ack {mind, delivery, reply?}`, `host.report {mind, tasks?, spend_usd?}`,
`host.stopped {mind, stop}`, `host.limit {reason (budget|model_limit|limit|failed|workspace), mind?, detail?, until?}`,
`pack {action: add|remove|read|list, name, files | zip_base64, keep?, players?, required?, prompt?}`. Any call may carry `for` (a mind names the person
whose line it serves; another agent passes the ticket of the person's line). A mind's bearer token authenticates as the host agent with that mind ([minds](minds.md)).

All accept `dimension` (Overworld by default); long operations accept `wait` (default 30 s, up to 50): if the job
has not finished, return its description and continue with `job`. A snapshot image is returned once (`png_base64`);
the job then releases it. The 15 MCP tools (`assets/almighty/mcp/tools.json`, routed by `mcp/Tools`) follow Artem's principle, "few levers, each reaching
all the way down": nine world tools, `status` (+ player), `entities`, `command` (commands or function lines), `script`,
`view` (map/look/blocks/eye), `build` (+ undo), `area`, `job` (+ cancel), `bot`
(spawn/remove/list/state/act), and six mechanisms, `say`, `events`, `rule` (add/remove/list/types), `file`
(read/write/append/edit/list/search/history/undo/purge, and maps → the method `picture`), `mind` (open/set/close/list), `scope`. There is no `call`: a few `file`
paths are levers routed to their own method in `Tools.fileLever`, so the gate checks that method's rights and
friction (`packs/<name>` → `pack`, `rights/roles/<player>` → `role`, `rights/lifts/<kind>` → `grant`, both read and listed by `rights`, each written as
JSON text; `rights/asked/<id>` → `asked` and, with an empty text, `withdraw`; `rights/refused/` → `refused`); `changes`, `audit`, `players` and `pending` stay on `/rpc` (the owner's CLI); `undo {change}` and
`undo {history}` are also the `build` tool's `undo_change` and `undo_history`. A
mind never polls `pending`: when the question ends, `Decisions` appends the outcome as a note on its inbox
`mind/<m>` (`GmMindGameTests.aConfirmedCallOfAMindRuns`). `for` and `summary` are advertised on the tools with
effects only (a read passes a given `for` through). Before adding something, consider a script or rule;
add a separate tool only if it really prevents errors.

**One name for one thing.** A parameter is called the same in a tool, in `gm.call` and on `/rpc` (`from`/`to` were `start`/`end` in
the tools, for the Python adapter's sake, whose keyword `from` is; a script written with the other name failed, games of 29 and
30.12), so a tool's arguments pass through under their own names (`ToolsTest.aParameterHasOneName`; the exceptions are
the two that name an act of another method: `build {undo_change, undo_history, picture}`). What a method takes stands in its row
of `policy/Methods`; `Dispatch` refuses anything else before the gate asks anybody, and every refusal for a missing or
unknown parameter, a tool's or a method's, has its words from `Args.missing` and `Args.unknown`: what
was given and what is taken. `docs/develop/methods.md` is held to the rows by `ReferenceCoverageTest`.
Inside a call too nothing given is left out in silence: an object there (an op, a step, a delivery, a button) refuses the
fields nobody read (`Args.nothingElse`), and so are `arguments` that is no object. An argument that equals its schema's
default passes: some clients fill those in.

Results (06.12 P4, Anthropic's "Writing effective tools for agents"): a plain summary line (`mcp/Brief`), then the
result as compact JSON (no indentation), within its method's budget (`mcp/ResultBudget`: 20,000 characters by
default; `blocks` 60,000, `file` and `rules` 30,000, `bots` 48,000, `events` 12,000, `jobs` 3,000; at most 80,000, under Claude Code's 25,000-token
cut; a `file` read comes whole, up to `WHOLE_FILE`, since it is needed whole to write back; a longer one comes as its first part without a version, read on by `offset`; a longer datapack comes as the list of its files, read one by one). The tools that may answer over 50,000 characters
(`view`, `file`) declare it in `tools/list` (`_meta`, `anthropic/maxResultSizeChars`): without that Claude Code saves
the result to a file and shows its first 2 KB. The declared size also replaces the client's token cut for these two tools, so the
mod's own bounds are all that protects the context there. Past its budget the result keeps its shape: the largest array keeps its leading items (the largest string is cut where
no array is), the object says `truncated {cut, rest}` (a list ends with an item of only that) and a plain line after the JSON names the call that reads the
rest (a script, job or command is never told to run again for it): beside a narrower call where the method has one, the
whole answer, which `mcp/Answers` keeps for 15 minutes as `answers/cut-<id>.json` of the file tree, read in parts like any long file.
So every tool is read on in one way, on every profile and in scripts. It is in memory only and bounded (4 million characters an agent
or mind, 16 million in all, the oldest go; one longer than the first bound is not kept, and the note then names what there was
before: the job in a script, a narrower call, a script that reads the file), read only by the principal that got it, and only while its call acts for people
among those the answer was made for (`Dispatch.invoke` hands back the caller it worked out), since their rights decided it.
For the same reason all of them go when the policy or a role changes (`Policies.CHANGES`, taken before the call asks for its rights).
A program is told by the
result's `_meta` (`almighty/cut {whole?}`): `gm` in a mind's box (`mcp/gm/host/src/gm.ts`) reads on by it; a call that waits for a person's yes has
`almighty/pending`.
Tests: `AnswersTest`, `ResultBudgetTest.aCutAnswerIsKeptWholeWhateverTheTool`; a cut `events` page moves `next` to its last kept event (read without `after` it is the latest events and loses its oldest),
events say who their player is once per type and player, and the summary line is made from the kept result (a list's from the whole list); a line to the game
master that a page of the latest events leaves out is named (`earlier_lines_after`) and not counted as read. `status` is concise by default (players, tick rate, measured tps
and mspt, the caller's work and guards, who it is and whose rights it carries, `reply_privately`, and only when
present a setup to finish, connection problems or profile errors); `detail: true` or a list of `world, work, rights, connection,
norms, profile, style, setup, voice, bridge` adds sections (`ApiDetail`). `job {id}` gives an
entity list's result to who started it or holds `observe.players`, to anyone else its counts (`Job.payloadNeeds`) (likewise a comparison with a template, to who may build, and what blocks hold, decided claim by claim, to who asked and the owner alone: `Job.payloadOwn`), and leaves out what the caller knows (agent, scope, dimension, box) unless `detail: true`; the list keeps whose each job is. `rule list
{query}` lists the rules whose name holds it. The constant facts (profile, reply style, house
norms clipped to `McpEndpoint.Facts.MAX`) are said once in the MCP instructions, after the core and before the notes
index. `GmStatusGameTests.typicalResultsFitTheirBudgets` is the CI check: typical reads fit their budget whole and a
concise status stays under 2,000 characters.
