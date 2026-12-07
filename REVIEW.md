# Design review: problems from the 06.12 play session (P1–P4)

Independent review by an agent account that wrote none of the code under review. Basis: `origin/main` at `1f4da49`
(after the 06.12 fixes #625–#636), AGENTS.md (Engineering standards), docs/VISION.md, and public prior art cited
inline. Appendix A (bugs.en.md) did not arrive; the facts used are the problem statements and the bug summary sent
with the task (B1–B14) plus the commit messages of the merged fixes.

Structure: Step 1 is my own design, written before reading the lead's proposal. Step 2 critiques that proposal.
Step 3 is the final recommendation.

---

## Step 1: my own designs

### P1. Rights of long-lived work, helpers and work woken by other people's words

**What the code does today** (`policy/Gate.java`, `mind/Minds.java`, `docs/architecture/minds.md`). A call's rights
come from one of three things. With no ticket, the agent works at its trust floor. With a ticket (a player's line
delivered to the mind, held for `[minds] ticket_minutes` = 30), the call gets that player's role under the agent's
ceiling. A mind is capped by its opener and by every person it was opened for (`MindCap.capPersons`), minus `drop`.
Since #630 a mind's call that names nobody while it holds exactly one person's live line binds to that line (B1).
Rules re-check their creator at each fire. A button carries the sender's rights (B10). An approved script gets
`requester` and runs with the GM's full rights.

That is four separate answers to one question ("whose authority does this action carry?"): the ticket TTL, the
`for` parameter and its default, `capPersons`, and per-artifact creator checks. Each answer approximates the real
question differently, so they disagree at the edges. B1, B4, B9 and B10 all sit on those edges. The 30-minute
ticket is a clock standing in for "does this person still want this work?", and it is wrong both ways: it kills a
month-long task the owner wants, and for 30 minutes it keeps alive a ticket that the model may spend on something
else.

**The one rule I propose.**

> Every effect is checked, when it happens, against the **live** rights of its **principal**: the person whose request
> it carries. The code tracks the principal along the causal chain (line → turn → call → job / rule / helper mind /
> button / script call); words and the model never choose it. Along the chain, rights only narrow (agent ceiling,
> mind drop). Only the rights table widens them, including rows of the form "through game master X, role R may do
> Y over Z, until T".

Two derived clauses settle every case in the brief.

1. **Words carry their speaker; code carries its author.** Free text that a model reads and interprets acts with
   its speaker's authority at most. A deterministic artifact acts with the authority of whoever made it, limited to
   exactly what it encodes. Such artifacts are a button (exact call, `Tickets.own`), a declarative rule's
   `then` template (fields are escaped, `Declarative.Unsafe`), and an approved script. This is the line PostgreSQL
   draws between `SECURITY INVOKER` and `SECURITY DEFINER`, and the line CaMeL draws between control flow and
   untrusted data (Debenedetti et al., 2025). It removes the confused deputy in the way Hardy (1988) describes:
   the deputy never acts on ambient authority; it acts on the authority attached to the request.
2. **A model turn's principal is the person whose input woke it.** A turn woken by Q's line, or by a rule note
   carrying Q's words, acts as Q, capped by the mind. A turn woken by the work's own timer or rule acts as the
   work's owner, i.e. the person who asked for the work. A turn holding several people's lines acts as the minimum
   of them; better, the host delivers one person per turn. The model never picks a more powerful person. The `for`
   parameter remains only to narrow (act as less than the turn's principal), never to widen.

**Lifetime.** Work lives as long as its scope (the Scope mechanism already exists: pause, stop, undo, budget), not
as long as a ticket. The ticket TTL is deleted. Long work is visible to its owner (`/gm` list, status line) and
bounded by budget. Nothing expires on a clock unless its owner said so.

**Ownership changes.** A scope has an owner (a person). Anyone who could do the work themself may adopt it: the
owner, or anyone whose rights cover what the work does. `undo.any` holders may stop it. Adoption is an explicit act
by the adopter, never by words in a model's context.

**The brief's cases, under this rule:**

| Case | Outcome |
|---|---|
| Owner asks a helper mind for a long build; the helper works hours later | The helper's turns are woken by its own job or timer, and the work's owner is the owner, so it acts with owner rights. B1 and B4 disappear without a `for` default or a ticket. |
| A task lasting months | Lives in its scope until closed or stopped; each action is checked against the owner's rights at that moment. |
| An admin starts a server-wide task and is later demoted | The next action is checked live and refused above member. The work pauses itself (it does not fail silently), the work's owner and the server's owners are told once, and any admin or owner may adopt it. |
| A newcomer asks the owner's "chaos god" mind to bomb someone | The turn is woken by the newcomer's line, so the principal is the newcomer (member or guest). Bombing another player is refused, and the refusal names who can allow it. The god's own ceiling is irrelevant. |
| The owner deliberately lets players ask the god during an event | The owner adds one time-bound row: "through mind `chaos-god`, members may `explosives` over players in scope `event-…`, until 23:00". The table already has this shape for agents (`RightsTable.ForAgent`, `Row.until`); it needs widening from an agent name to a mind or scope path, because all minds run under the one host agent, and it is visible to the players it affects (principle 7). |
| Q clicks a button the owner's mind sent while serving the owner | The button was minted under the owner's request, so it carries the owner's authority for exactly that call. Q's click is the trigger and Q's consent for effects on Q. |
| Q clicks a button the mind minted while serving Q | Q's authority. No escalation through buttons (fixes the B10 shape). |
| An owner rule reacts to chat ("when anyone says *smite me*, smite them") | The rule is the owner's code with escaped fields: owner authority, exactly the template. |
| An owner rule `deliver`s Q's chat text to a mind | The note carries Q's words, so the woken turn acts as Q. |

**Residual risk, said plainly.** A mind that serves both the owner and others has the others' text in its context.
A later turn woken by the owner may still be steered by that text. Code cannot rule this out, and that is the
limit stated in VISION ("not promised: keeping secrets told to an AI"). Three things narrow it: one companion mind
per person (already the default route), undo, and audit. A mind's listing could say "this mind has read lines from
N people" so the owner can see when a mind is shared.

**What agents see.** Every result names its principal (`as: "Artem (owner)"`) instead of the `for` marker. A
refusal names the principal, the missing node, and who can allow it. A mind's envelope says who woke this turn and
with what rights; that is already partly there as `for` and `lacks`. `mind.open` keeps `unasked`, renamed to what
its timer and rule turns will act as.

**What players see.** Fewer refusals of the owner's own work. A newcomer gets a one-line refusal naming who can
allow it. A demoted admin's work says it paused and who can take it over. During an event, players can see that the
owner lifted a default.

**Pros.** One rule for all carriers. Deletes ticket TTL, `capPersons`, the `for` default and its "several persons"
branch. Closes the confused deputy by construction, not by prompting. Uses existing mechanisms (Scope, rights-table
rows, grants).

**Cons and costs.** Every carrier must record its principal: rule specs (they already have `creator`), buttons
(they have `Tickets.own`), jobs (they have `requester`), mind deliveries, and helper-mind notes. Mind-to-mind notes
must carry the principal of the turn that wrote them. The host must say which delivery woke a turn; it already
knows, because a turn starts from a delivery id. Live checks per action cost a rights lookup per effect; the table
is cached (`Policies.CHANGES`), so this is cheap.

Prior art: Hardy, "The Confused Deputy" (1988); RFC 8693 (OAuth token exchange: delegation with an `act` chain,
where the actor never exceeds the subject); MCP security best practices (confused deputy, no token passthrough);
CaMeL; PostgreSQL `SECURITY DEFINER` and `SECURITY INVOKER`. URLs are in Sources.

### P2. GM scripts froze the world for 7–27 s

**Facts.** `Api.script` runs Groovy on the server thread with `server`, the live `ServerLevel` and entities in
scope. `ConditionalInterrupt` checks a deadline only at Groovy loop, method and closure entries, so a Java call
(file IO, chunk loading, a long command) cannot be interrupted (`Scripts.java:31-35`). #631 made file IO a
compile-time refusal and reports overruns. That stops the observed cause; it does not change the model. Any other
blocking Java call still freezes the server. The JVM also has no safe way to kill a thread: `Thread.stop` throws
`UnsupportedOperationException` since JDK 20.

**Why "just move it to another thread" is not enough here.** CC:Tweaked can run Lua off-thread because Lua code
reaches the world only through peripheral and API functions that the mod marshals to the main thread as tasks under
a per-tick time budget. Its config has main-thread time limits (`max_main_global_time` 10 ms and `max_main_computer_time` 5 ms per tick by default), and computers that run "too long without yielding"
are aborted. A Groovy script holding `server` has the whole JVM. It can call `level.setBlock` directly from any
thread, which is a data race on the world (Paper adds `AsyncCatcher` for this reason). Moving today's scripts
off-thread as they are would turn freezes into corruption, which is worse and violates VISION's hard-wired "the
server does not crash or corrupt the world".

**My design: one script runtime, two kinds of access, chosen by what the script touches.**

1. **Mediated scripts (the default, every role with `engine`-lite rights).** A script runs on a worker thread, one
   bounded pool per server. The pool size and the per-caller count are rights-table "max" rows. Inside the script,
   `gm` exposes the bridge methods themselves (`gm.call("blocks", …)`, `gm.build(…)`, `gm.command(…)`). Each call
   goes through `Dispatch.invoke` with the script's principal (P1), which gives the gate, journal and audit on every
   call. World work is queued to the server thread and runs inside `work.ms_per_tick` like any job. Values in and out
   are plain data (JSON-like maps, positions, SNBT), never live game objects. The script is a job in a scope: pause,
   stop, budget, undo. Undo is full, because every effect went through journaled methods; today a script's Java
   edits make the change `partial`. Cancellation uses the interrupt check plus `Thread.interrupt`. A worker stuck in a Java call does not freeze the world. Copy CC:Tweaked's monitor: after a soft abort (7 s) and a hard abort (1.5 s later), it interrupts the worker, marks it abandoned and starts a new one. Our pool counts abandoned threads against its cap, so a stuck script costs one slot, never the server.
   This is the CC:Tweaked model, and it is the same composition VISION principle 1 asks for: a program over the
   primitives, not a new primitive.
2. **Engine scripts (raw game objects; `engine`, owner-only by default).** Raw access stays on the server thread,
   because that is the only thread where touching `ServerLevel` is correct. An engine script runs on the worker too.
   Its raw access happens only inside `gm.sync { … }` blocks, which run on the server thread under a short deadline
   (default one tick budget, e.g. 50 ms). The existing `ScriptGuard` (Groovy AST) refuses known blocking calls inside
   `sync` blocks: file IO from #631, synchronous chunk loads, `Thread.sleep` and joins. Code outside `sync` that
   touches game types is refused at compile time where the AST can see it (best-effort, since Groovy is dynamic).
   This is the owner's code by VISION Limits ("equals access to the host"), so best-effort is acceptable there and
   stated as such.
3. **Rule scripts stay synchronous**, and correctly so: a rule on a loader event must decide `cancel` inside the
   event. They keep the per-fire budget and auto-off (`budget_ms`, 20×budget abort). The guard's blocking-call
   refusals apply to them as well. A rule that needs long work starts a mediated script or a job.
4. **The 10 s cap becomes a sync-block cap**, measured in milliseconds, for engine `sync` blocks and rule scripts.
   Mediated scripts have no wall-clock cap. They have a budget (CPU time, effects per second through the job budget)
   and a scope; that is how jobs already work.
5. **The missing primitive that drove B2.** The 06.12 scripts read region and NBT files because they wanted world
   data outside loaded chunks. The right answer is a job that leases chunks (the `area.prepare` path) and reads them
   within the tick budget, exposed to scripts as `gm.call("blocks", …)` after a lease. Without it, agents will keep
   reaching for raw IO.

**What agents see.** `script {code}` returns at once with a job id when the script runs longer than its `wait`, like
`build` does. `job` shows progress and `println` output. Engine-only features name `engine` in the refusal.
**Players see** no freezes from mediated scripts. A runaway engine block is reported with who ran it (already there
since #631).

**Pros.** The world cannot freeze from mediated scripts, and it cannot be corrupted. Every effect is gated and
undoable. There is one runtime. The runtime reuses jobs, scopes and `Dispatch`.

**Cons.** Mediated scripts are slower per world access: each call is a hop to the server thread. Bulk operations
therefore belong in batch methods (`blocks` over a box, `build`), not in per-block calls. That is also better for
the agent. Engine scripts still cannot be pre-empted inside a Java call; this is a JVM limit, so the sync cap stays
best-effort and the overrun report stays.

### P3. Typed input to the GM is capped at 256 characters

**Facts.** The vanilla chat box and the chat packet cap a typed line at 256 characters on every node (the command packet allows 32,767 today, but the chat box cuts what a player types at 256).
Voice already carries 2000 characters through the optional `almighty:ui` channel (#633). B8 (#626) fixed the GM
side, where a reply came out as a run of short lines. The input side remains.

**My design, in order of reach.**

1. **Universal, every node, every client, Bedrock through Geyser included: turn batching, not text merging.** When a
   person sends several lines to the GM within a short quiet window (default ~3 s after the last line, a setting),
   the host delivers them as one turn: one delivery holding several lines, each kept verbatim with its own id. The
   mind sees the whole thought before it answers. Nothing is concatenated or altered. The `batch` delivery mode and
   `delivery` setting already exist; this is a per-person debounce on `live`. Debounce is ordinary chat-bot
   practice, and it costs one short wait per message. The routing note tells the mind that typed lines cap at 256
   characters and that a long message may arrive as several lines.
2. **26.x: a long-text dialog.** `/gm` with no text (or a `[✎]` button in GM messages) opens a vanilla dialog with a
   multiline `minecraft:text` input. Submit with a `dynamic/custom` action: it reaches the server as a `custom_click_action` packet whose NBT payload may be up to 65,536 bytes. `dynamic/run_command` with `/gm $(text)` would reuse the existing command, and the command packet allows 32,767 characters, so length is no obstacle there. But multiline text contains newlines, which vanilla does not allow in chat or command strings (I recall it kicking the client; not confirmed on each node), so the custom payload is the safer route. Check both on each 26.x node before choosing; the custom route may need a small mixin where the loader has no event for custom clicks, and the PR states that reason. The server handles the payload as that player's line, verified as their
   own request. The cap is the GM's own setting (e.g. 2000, the same as voice). This is vanilla UI, needs nothing on
   the client, and the mod already opens dialogs (`Mc.confirmDialog`). Bedrock players do not get Java dialogs, so
   they fall back to 1.
3. **1.21.1: the optional client's screen.** A multiline box sent over `almighty:ui` (the same path and limit as
   voice). Without the client, 1 applies. I considered a writable book; I rejected it because it needs an item in the
   inventory and a player-held book, which is intrusive and not "meet players where they are".

**What players see:** long messages answered once and whole. On 26.x, a clean multiline box. **Agents** see one
turn with all of a person's recent lines.

**Pros.** Option 1 alone fixes the experience everywhere. Options 2 and 3 are additive and use vanilla or existing
channels. **Cons.** A short debounce delay on every first reply. That is why the window is a setting, and why it ends
early when the line ends with sentence punctuation and is short, which rules out "probably more coming".

### P4. Context grew from 31k to 292k tokens; tool results are large

**Facts.** `status` bundles rights, norms, profile, style, setup, voice, bridge saturation and friction
(`Api.java:101-135`). Every MCP result is a summary line plus **pretty-printed** JSON (`McpProtocol.PRETTY`), and
indentation alone is a large share of the tokens in nested results. `job` returns the full job description. #636
added host compaction past `compact_at_tokens`, which treats the symptom; the cause is the volume per call.

**My design.**

1. **A result budget per tool, enforced in one place.** `McpProtocol` serialises compact JSON (no pretty
   printing). Each tool declares a default size. Past it, the result is cut at a meaningful boundary, with
   `truncated: true` and the exact call that gets the rest (a cursor or `offset`). One mechanism serves all tools.
   Anthropic recommends exactly this ("pagination, range selection, filtering, and/or truncation with sensible
   default parameter values"; Claude Code caps a tool response at 25,000 tokens by default).
2. **Concise by default, details on request.** `status` returns what changes turn to turn (players, tps, the
   caller's rights summary, pending asks). The rest (norms, profile, style, setup, voice, bridge, friction) moves
   behind `status {detail: [...]}` or into the MCP instructions and notes, which are read once and cached. `job`
   returns state, progress and errors; the full plan or payload only with `detail`. Anthropic's guide calls this
   `response_format: concise | detailed`. One shared parameter name across tools is enough.
3. **Return deltas, not snapshots, for things that are polled.** `events` already pages with `after`. `job` and
   `status` should return "what changed since `after`" when asked again. Envelopes (`touching`, `lacks`) should be
   sent when they change, not on every line.
4. **Errors that act.** Refusals already name who can allow them (principle 4). Keep that, and make sure every
   error says the next call to make, as the B2 overrun message does now.
5. **Measure it.** The live harness should record tokens per tool result. CI should fail a shipped tool whose
   typical result grows past its budget, which the notes length checks already do for the instructions. This makes
   P4 a tested invariant (AGENTS.md "test invariants").

**What agents see:** smaller results with the same summary line, and `detail` for the rest. **Players see** faster
replies (B6: the first reply went from 7 to 15 s as context grew) and cheaper GMs.

**Pros.** Fixes the cause, and it is cheap: one serialiser change, then per-tool defaults. **Cons.** It needs care
so the concise form does not drop what the model needs for its next step. The live measurement is the judge.

---

## Step 2: critique of the lead's proposal

Read only after Step 1 was written. Each point is marked as **agree**, **gap**, **wrong** or **risk**.

### P1

| Lead's point | Verdict |
|---|---|
| Every action is checked live against the rights of the person whose request it serves | **Agree on "live"**: it fixes the demotion case and deletes the 30-minute ticket. **Gap**: who decides whose request an action serves? If the model decides (today's `for`, or a default the model can override), a turn woken by a newcomer can claim to serve the owner, which is the confused deputy again. The rule must say that the code decides from the causal chain, never from words or parameters. The lead's last-but-one point covers this for mind turns; it has to be the general rule, not one case. |
| Work lives until closed or `/gm stop`; no ticket, no mandatory `for` | **Agree.** Add: bounded by its scope's budget, and listed for its owner, so months-long work is never invisible. Keep `for` only as a way to narrow; it must never widen. |
| Work can change owner (adoption) | **Agree**; this is the same as mine. Adoption must be an explicit act of the adopter through the gate, never a model's call made "for" someone. |
| When the owner loses rights, work is refused above them and the owner is told | **Agree, with one change**: pause the work instead of letting it fail at each step, and also tell the server's owners and admins (the demoted person may not care and cannot adopt it). Otherwise a demoted admin's month-long task becomes a stream of refusals in the audit. |
| A mind turn woken by a player's message is capped by that player's rights | **Agree; this is the key clause.** **Gap**: it is stated for mind turns only. The same question exists for buttons (B10), rule notes that carry another player's chat text, helper-mind notes and approved scripts (`requester`). Without one rule covering them, the next session will find the same bug in another carrier. My Step 1 rule covers them all: words carry their speaker; code (button, rule template, approved script) carries its author, for exactly what it encodes. **Gap**: a turn holding lines from several people (batch delivery, or my P3 debounce) is unaddressed; it should act as their minimum, or the host should deliver one person per turn. |
| "Players may ask the god" is a row the owner grants in the rights table | **Agree in principle** (mechanism, not policy). **Gap / feasibility**: the table already has the "through whom" dimension for agents (`RightsTable.ForAgent(agent, role)`, the `[agents.<name>]` rows) and time-bound rows (`Row.until`). But every mind runs under the one host agent (`gm`), so "through mind `chaos-god`" cannot be written today. The fix is general and small: widen `ForAgent` to a path the request takes (agent, or a mind or scope path under it), not a new mechanism. The plan should name that widening, or the event case gets expressed as a special case. |
| (missing) | Residual risk of mixed context (a mind that read others' lines, woken later by the owner) is not mentioned. It cannot be fully prevented by code; it should be stated and narrowed (one mind per person by default, a visible "shared mind" marker). |

**Overall P1:** the lead's direction is right and close to mine. Mine is better in stating one causal rule that
covers every carrier and in naming the table dimension the event case needs. The lead's is better in one respect:
it is shorter and easier to turn into a plan.

### P2

| Lead's point | Verdict |
|---|---|
| Scripts run on their own thread (CC:Tweaked-style) | **Wrong as stated for today's scripts.** CC:Tweaked works because Lua reaches the world only through APIs the mod controls. Our scripts get `server`, live `ServerLevel` and entities (`Api.java`, `vars.put("server", …)`). Off-thread, any direct call such as `level.setBlock` is a data race on the world. "Queue each world access" cannot be done for arbitrary Java calls: there is no interception point (Paper needed `AsyncCatcher` checks for this, and those only detect). Without removing raw objects from off-thread code, this turns freezes into silent corruption, which VISION hard-wires as forbidden. It is feasible only if the off-thread script gets a mediated API (data in and out, world calls through `Dispatch`) and raw access is kept in short server-thread blocks for `engine` holders, as in my Step 1. |
| Each world access queued to the server thread within the per-tick budget | **Risk (performance).** If each access waits for the next tick, a loop of 10,000 reads takes 500 s (20 per second). The queue must be drained continuously during the tick's budget window, or the API must offer batch calls (`blocks` over a box). This is a design detail, but it decides whether agents can use the feature. |
| World never freezes | **True only for mediated scripts.** Rule scripts must stay on the server thread: a rule on a loader event decides `cancel` inside the event. The proposal says nothing about rules. |
| Drop the 10 s cap | **Agree for off-thread scripts, with a replacement.** A stuck worker cannot be killed (`Thread.stop` is unsupported since JDK 20), so the cap becomes a bounded pool (per caller and per server, as rights-table rows), a scope budget, and `stop`. Server-thread blocks keep a cap in milliseconds. |
| (missing) | **Undo.** Today a script's Java edits are not journaled (the change is `partial`). A mediated runtime whose world calls go through `Dispatch.invoke` gives full undo and per-call rights checks (P1) for free. The lead does not claim this, and it is the strongest argument for the redesign. |
| (missing) | **The cause of B2.** Scripts read region files to see unloaded chunks. A leased-chunk read job (the `area.prepare` path) is the primitive that removes the reason. |

**Overall P2:** the lead names the right model but skips the part that makes it safe in a JVM. Mine is better here.
This is the most important correction in this review.

### P3

| Lead's point | Verdict |
|---|---|
| 26.x: `/gm` without text opens a vanilla dialog with a multiline input | **Agree.** Prefer a `dynamic/custom` submit (a custom click payload, up to 65,536 bytes) over `dynamic/run_command`. Length is not the issue, because the command packet allows 32,767 characters today. Newlines are: vanilla does not allow them in chat or command strings, and I recall it kicking the client; check on each node. Bedrock players (Geyser) do not see Java dialogs. |
| 1.21.1: long input via the optional client | **Agree**, the same channel as voice (#633). **Gap**: vanilla 1.21.1 clients and Bedrock players keep the 256 cap, and the 1.21.1 node is the one Open Skies runs. |
| No merging of chat lines | **Agree** that text must not be concatenated or altered. **Gap**: rejecting merging leaves out the only universal fix, which is batching a person's lines that arrive close together into one turn (each line kept verbatim). That works on every node, every client and Bedrock, and it prevents the GM from answering half a thought. It is a delivery setting (the `batch` mode already exists), not a scenario mechanism. |

**Overall P3:** the lead's proposal is correct but incomplete. Mine adds the universal layer.

### P4

| Lead's point | Verdict |
|---|---|
| Audit all tools against Anthropic's guide: concise by default, `response_format`, pagination and filters, actionable errors | **Agree on the direction; it is a process, not a design.** **Gaps**: (1) the cheapest win is concrete and global: `McpProtocol` pretty-prints every result's JSON (`PRETTY`), and indentation alone is a large share of the tokens in nested results; (2) truncation and budgets belong in one place (`McpProtocol` or `Dispatch`), not tool by tool (AGENTS.md: one mechanism per job); (3) polled results (`status`, `job`) and envelopes (`touching`, `lacks`) should be sent as deltas or only on change; (4) without a measured invariant (tokens per result in the live harness, a CI bound), the audit decays. **Over-engineering risk**: a per-tool `response_format` enum on every tool adds surface; one shared `detail` parameter is enough. |

**Overall P4:** compatible. Mine is more concrete and testable; the lead's names the right reference.

---

## Step 3: final recommendation

**P1, rights.** Adopt one rule and delete the special cases it replaces. Every effect is checked at the moment it
happens against the live rights of its principal, the person whose request it carries. The code tracks the
principal along the causal chain; neither words nor the model ever choose it. Words carry their speaker: a model
turn acts as the person whose input woke it (a line, or a rule note carrying their words); a turn woken by the
work's own timer or job acts as the work's owner; a turn holding several people's lines acts as the weakest of
them. Code carries its author, for exactly what it encodes: a button as whoever's request minted it, a declarative
rule's template as its creator, an approved script as the owner. Rights only narrow along the chain (ceiling, drop,
scope). The only widening is a rights-table row; widen `ForAgent` from agent names to mind and scope paths, so an
owner can write a time-bound "players may ask the god for X during the event" row. Work lives as long as its scope,
with no ticket TTL. `for` stays only as a way to narrow. Ownership moves only by an explicit adopt, by someone whose
own rights cover the work. When the owner loses rights, the work pauses, and its owner plus the server's owners and
admins are told once. Delete: `ticket_minutes`, the `for` default and its several-persons branch, and `capPersons`
as a separate concept. Test: a newcomer's line cannot make an owner-run mind act above the newcomer, through a mind
turn, a button, a rule note or a helper mind. A demotion pauses running work at its next effect.

**P2, scripts.** Do not move today's scripts to another thread as they are: they hold live game objects, and that
would trade freezes for world corruption. Split the runtime by access instead. The default runtime is a mediated
script on a bounded worker pool. Its only world access is `gm.call(<bridge method>, …)` through `Dispatch.invoke`
with the script's principal; world work is queued to the server thread and drained continuously within
`work.ms_per_tick`. Values in and out are plain data. It runs as a job in a scope, with pause, stop, budget and
full undo. It has no wall-clock cap; pool slots per caller and per server are rights-table rows. Raw game objects
stay `engine`-only (owner by default) inside short `gm.sync {}` blocks on the server thread, with a cap in
milliseconds and the AST guard refusing known blocking calls. Rule scripts stay synchronous, because they decide
`cancel` inside the event, with today's budgets. Add a leased-chunk read job, so agents do not reach for region
files. Test: no mediated script holds the server thread past one tick budget, and every effect of a mediated script
is journaled and undoable.

**P3, long input.** Three layers, all universal. (1) Every node and every client, Bedrock included: the host
delivers a person's lines that arrive within a short quiet window (a setting, about 3 s) as one turn, each line
kept verbatim, so the GM answers the whole thought once; the routing note states the 256 limit. (2) 26.x: `/gm`
with no text, and a small button on GM messages, opens a vanilla dialog with a multiline text input. It submits
through a `dynamic/custom` action (newlines are not allowed in command strings), with the same cap as voice (2000). (3) 1.21.1: the optional
client's multiline box over `almighty:ui`. No text is concatenated or altered. Test: the dialog's submission
arrives as the player's own line, whole up to the cap, and lines inside the window arrive as one delivery.

**P4, tool output.** Fix the volume per call in one place, then tune each tool. Stop pretty-printing result JSON in
`McpProtocol`. Give every tool a default result budget, enforced centrally, with `truncated` plus the exact call to
get the rest (cursor or offset). Make `status` and `job` concise by default, with one shared `detail` parameter for
the rest. Move static content (norms, profile, style, setup) into instructions and notes, which are read once.
Send polled state and envelopes (`touching`, `lacks`) as deltas or only on change. Keep the actionable refusals.
Then make it an invariant: the live harness records tokens per tool result, and CI bounds the typical size of each
shipped tool's result. Use Anthropic's "Writing effective tools for agents" as the checklist, not as the plan.

---

## Sources

Checked on 07.12.2026.

- Hardy, "The Confused Deputy", 1988: https://css.csail.mit.edu/6.566/2011/readings/confused-deputy.html
- RFC 8693, OAuth 2.0 Token Exchange (delegation vs impersonation; the nested `act` chain, §1.1 and §4.1): https://www.rfc-editor.org/rfc/rfc8693.html
- MCP security best practices (confused deputy; servers "MUST NOT accept any tokens that were not explicitly issued for the MCP server"): https://modelcontextprotocol.io/specification/2025-06-18/basic/security_best_practices
- Debenedetti et al., "Defeating Prompt Injections by Design" (CaMeL): untrusted data never changes control flow, and capabilities are checked at each tool call. https://arxiv.org/abs/2503.18813
- PostgreSQL `SECURITY INVOKER | DEFINER`: https://www.postgresql.org/docs/current/sql-createfunction.html
- CC:Tweaked worker threads and monitor, which abandons and replaces stuck workers (`TimeoutState`: 7 s soft abort, then 1.5 s to a hard abort): https://raw.githubusercontent.com/cc-tweaked/CC-Tweaked/mc-1.21.x/projects/core/src/main/java/dan200/computercraft/core/computer/TimeoutState.java
- CC:Tweaked main-thread budget and `computer_threads`: https://raw.githubusercontent.com/cc-tweaked/CC-Tweaked/mc-1.21.x/projects/common/src/main/java/dan200/computercraft/shared/config/ConfigSpec.java
- CC:Tweaked `@LuaFunction(mainThread=true)`: https://tweaked.cc/javadoc/dan200/computercraft/api/lua/LuaFunction.html
- `Thread.stop` always throws `UnsupportedOperationException` (JDK 20+): https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html#stop()
- Paper/Spigot `AsyncCatcher` throws on world access off the tick thread. It detects; it does not marshal. https://raw.githubusercontent.com/PaperMC/Paper/main/paper-server/src/main/java/org/spigotmc/AsyncCatcher.java
- Dialogs: the `minecraft:text` input (`max_length` default 32, `multiline`), `dynamic/run_command` and `dynamic/custom`. https://minecraft.wiki/w/Dialog , https://minecraft.wiki/w/Java_Edition_1.21.6
- Protocol: chat String(256); chat command String(32767); `custom_click_action` payload at most 65,536 bytes. https://minecraft.wiki/w/Java_Edition_protocol/Packets
- Book and quill (100 pages × 1,023 characters), considered and rejected for P3: https://minecraft.wiki/w/Book_and_Quill
- Anthropic, "Writing effective tools for agents — with agents": pagination, filtering and truncation with sensible defaults; Claude Code caps a tool response at 25,000 tokens; a `response_format` of concise or detailed (about a third of the tokens in their example); actionable errors. https://www.anthropic.com/engineering/writing-tools-for-agents
- Anthropic, "Effective context engineering for AI agents": tool-result clearing, compaction, just-in-time retrieval. https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents
- MCP tools (`structuredContent` with a text copy, `outputSchema`, `resource_link`, `isError`) and cursor pagination: https://modelcontextprotocol.io/specification/2025-06-18/server/tools , https://modelcontextprotocol.io/specification/2025-06-18/server/utilities/pagination
