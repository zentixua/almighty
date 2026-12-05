# Scripts and rules

Groovy scripts and event rules.

- `script/`: Groovy scripts (`Scripts`: compilation with a deadline, execution), scripts' `gm` variable (`ScriptApi`),
  values ↔ JSON (`Json`: position `[x, y, z]`, block string as in `/setblock`, NBT as SNBT, event via its `getX()`).

- `rules/`: rules (`Rules`), subscribing to any game-bus event, budgets, persistence with the world
  (`<world>/almighty/rules.json`); `neoforge/EventTypes`: all NeoForge and mod events from FML scan data.

## Scripts, declarative rules and budgets

Scripts and rules run Groovy on the server thread. Variables: `server`, `gm` (`command`, `commandAs(entity, …)`
as an entity, `emit(data)` as an `emit` feed event, `fields(event)`, `player(name)`, `level(dim)`, `bot(name)` with
`act(steps[, replace])`, `send(packet)`, `ship(name)`/`ships()` for Sable ships), `state` (shared map until server
stop), plus `args` for scripts, `event` and `rule` for rules. Common game classes are imported (`Scripts.IMPORTS`).
A rule without a script writes event properties to the streams (below owner, that, `emit`, `wake` and a `say` to its creator or everyone, or a `command`, filled with fields beyond who (a place, a dimension, what they hold; G78, `Declarative.observes`) need `observe.players`,
checked at add and at each fire: the fields carry players' names and places); a rule script's return value is ignored; only
`gm.emit` writes to the feed.

Declarative rules (`rules/Declarative`, plan 4.12; node `almighty.rules`, builder): `when` (conditions on the
event's fields as a rule without a script reports them: equal, `ne`, `lt`, `gt`, `in`, `contains`, `exists`) and
`then` (`cancel`, `emit`, `script`, `{say, to?, style?}`, `{command}`, `{wake}`). `{wake: note}` (E5.3, ADR-5) opens or
joins a system request of the creator's agent (`Requests.system`: subject `rule:<name>`, named, taken only by that
agent; `system`, `creator` in `requests.take`): a player's rule mints a ticket for its creator, so the agent acts with
the creator's rights; the agent's own or the owner's rule has none and the lease acts unasked (`Dispatch.Binding.system`).
Wakes within a second (`Requests.WAKE_MERGE_MS`) add only their key line (who and where, `Declarative.key`, 64 at most,
then a count) to the open request's last undelivered message, so a burst keeps every name; the note and event fields
are clipped. Wakes are not saved in `requests.json` (`GmRuleGameTests.aBurstOfWakesIsOneRequestWithEveryName`). Each wake is a model
turn the owner pays for: a rule wakes at most `scripts.wakes_per_hour` times an hour (default 20; `rule.add
{wakes_per_hour}` asks for fewer, never more; `rules/WakeBudget`, a sliding hour), past it the rule turns off with
reason `wake_budget` (`rule.off`); the system request carries `wakes_this_hour` and `wakes_per_hour` so the harness
counts them in the owner's budget (`WakeBudgetTest`, `GmRuleGameTests.aRulePastItsWakeBudgetTurnsOff`). One rule lever (E5.1, ADR-5): a Groovy
script is the `script` action of a declarative rule (`rule.add {script}` alone is `then: ["script"]`; with `then` it
runs where `"script"` stands, else last), so `when` stands beside it, every action runs as the creator through the
same per-fire rights check (`engine` for a script) inside the rule's journal change (its commands are recorded each
at the command; a script's own Java edits are not, so a fire that ran a script marks the change partial, `script`;
a `script` call likewise), and a script alone builds no
event fields (`Decl.needsFields`). `{path}` fills say text with any value, but `to` and
commands only with plain names, ids and numbers (`Declarative.Unsafe`: chat text never becomes a command). A rule
is bound to its creator (`creator` and `expires` in its saved spec, set by the server, never by parameters): the
requester of the `rule.add` call, or the agent unasked; the owner's rules (console, internal, an owner's request,
an agent whose floor is owner) have no TTL and no re-checks. Below owner the TTL is at most `[defaults] rule_ttl_days_below_owner` (7) days, and every
fire asks `Guard` (`rules/RuleActions`) again: no `almighty.rules` any more → the rule turns off; a cancel only
where the creator may build (`build`, zones, claims; an event without a block or entity place needs the owner at
add time); say with `speak.reply` or `speak.all`; commands as the creator (their own source and level under the
ceiling, the agent at its floor's level at the event's place), through the deny list and `CommandZones`; on a
by-effect world the filled command is decided by effect as the creator (`EffectDecisions.decideRule`; G126: what it does to another player is unrestorable, a rule keeps no player; kinds in the profile
with the owner's grants, the role's level, content limits, amounts read at that level; what undo cannot restore is refused, an owner's question at each fire), and a
refusal for rights turns the rule off at that fire (`Guard.TURNS_OFF`; E1.2, `GmRuleGameTests.ruleCommandsAreDecidedByEffect`). Without
`undo.any` (an admin's by default, a row of the rights table), `rule.remove` (and a same-named `rule.add`) touches only
rules made for you. The creator's rights are
cached per rule for a second or until the policy or a role changes (`Policies.CHANGES`); a script rule needs
`engine` again, a rule with commands `command`. A rule's command template gets a command call's checks at add time
(no `run_command`/`suggest_command`/`[Almighty]`; by effect a template without `{fields}` is decided as the creator, so a kind they lack is refused at add); a say's text gets the GM's own say check, at add and at each fire
(`Forgery.text`: no `[Almighty]`, no game master's name as a speaker; #593, `GmRuleGameTests.aRuleSayMayNotSpeakAsAGameMaster`); a say is a
reply only as a chat line to the creator themself. A cancel tells the player it stopped which rule and whose, at most once a minute per rule (G22,
`almighty.rule.canceled`; `GameEvents.player`), and `/almighty whoami` lists the live rules that cancel
(`Rules.cancelling`; `GmRuleGameTests`). Pause of one agent stops its rules; pause of all stops every rule an agent made. A rule is never made
through an admin's one-call approval. Saved rules keep their file's `expires` verbatim; any rule's `ttl_hours`
expires. Time counts toward `budget_ms` from the rights check on, a non-matching `when` included. Owner-approved scripts: `script {name, args}` (node
`almighty.scripts.run`, builder) runs `config/almighty/scripts/<name>.groovy` only while its SHA-256 matches the
one `/almighty script approve <name>` pinned (`scripts/approved.json`); any edit needs a new approval. The script
gets `requester` (UUID or null) and runs with the GM's full rights: it is the owner's code.

A rule disables itself (`rule.off` with a reason; stays in `rules`) on: average time above `budget_ms` per tick
over the last 20 ticks; one run over 20×`budget_ms` (at least 50 ms; the first such abort emits only `rule.error`);
10 consecutive errors (`rule.error` at most once a second); over 200 feed entries in 20 ticks; an event off the
server thread. Disabling stops bots its script controlled (`act`, `send`) at the start of their next tick:
programs removed, keys released (`bot_stopped`, `bots_stopped` in `rule.off`). Otherwise a disabled autopilot's
controls would stay held (nose-down control → aircraft into the sea). `limit` removes the rule permanently
(does not stop bots: a planned end). Emergency switch: `scripts.enabled` in `config/almighty-common.toml`.
A persisted rule that could not load at startup (scripts disabled, event missing) stays in `rules` as `unloaded`
and in the file until removed by name; move an unreadable rules file aside (`rules.json.bad`).
