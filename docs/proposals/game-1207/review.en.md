# Blind review of design.en.md

A fresh agent on the same account (claude3, general-purpose subagent) received only the first `design.en.md` and the
code (origin/main 1d65f791 worktree, the pinned Agent SDK's `sdk.d.ts`, the project rules and architecture pages), not
the analysis or my reasoning. Its task was to attack each item on the three criteria and on correctness against the
code. Its full raw report, with file:line for each claim, is kept outside the repository. It confirmed every
citation it did not flag. I re-checked each finding below in the code before acting on it.

Verdict of the review: B, C, D sound in substance with corrections; E and F as first written did not fix what failed;
G borderline; dropping O5 justified; every O1-O9 covered.

## Blocking

| # | Finding | Checked | Resolution |
|---|---|---|---|
| B1 | F does not fix the black screen: the worker's frames were `Invisible:1b,Fixed:1b`, and `view/EyeView.java:86` drops invisible entities before drawing, so a map renderer would never run for them; the proposed test used a visible frame and would pass with the bug intact. | Yes: the filter at `:86`; the summons in worker #2's transcript carry `Invisible:1b,Fixed:1b`. | **Fixed.** F now draws filled maps on frames also when the frame is invisible; the cause names the filter; the GameTest uses an invisible fixed frame (and a visible one). |
| B2 | E's corrected note (`gm.sync { s, g -> g.ships() }`) works only for the owner: `gm.sync` is 403 `owner_only` below the owner (`Api.java:508-516`). A bridge method `ships` exists (`Api.java:351`). | Yes. | **Fixed.** The note and the new error text point to `gm.call('ships', [...])` for everyone; `gm.sync` only for the owner's code. |
| B3 | E's "`describe()` returns plain data" cannot be done as written: `Ship.describe()` is an interface method the bridge also uses (`world/Ships.java:71`). | Yes. | **Dropped** that part; with `gm.call('ships')` scripts already get plain values (`ScriptCalls.java:94`). E is now instructions plus one error message. |

## Major

| # | Finding | Checked | Resolution |
|---|---|---|---|
| M1 | A: a worker can escape its scope: the hook stamped `scope` only when absent, and a relative name resolves below the root (`ScopePaths.java:69-87`), so a worker naming a child acts in a sibling tree that the TaskStop stop misses (O4 again). | Yes. | **Fixed.** The hook always sets the subagent's scope (a model-given value is replaced); worker.md no longer offers naming a child; host test checks the replacement. |
| M2 | A: every worker call would 400: the real `agent_type` is `almighty:worker`, and `:` is not allowed in a scope name (`ScopePaths.java:15`); no fallback at the depth limit (6). | Yes (`almighty:worker` in the subagent meta files). | **Fixed.** Slug = part after the last `:`, reduced to `[A-Za-z0-9_-]`, cut to 20 (`worker-ac857e89`); at the depth limit the subagent shares the current scope (today's behaviour), logged. |
| M3 | A: stopping an empty scope when a subagent finishes breaks a resumed subagent (`SendMessage`; its calls would 409); not stopping fills the tree (prune takes only stopped leaves; at 1000 `open` is 429). | Yes. | **Fixed.** Nothing is stopped when a subagent finishes. Scopes made implicitly by the per-call field are marked `implicit`; prune also drops implicit live leaves with no live artifact, no child and nobody's current; a resumed worker makes its scope again. Unit test added. |
| M4 | A: `scope list` would not show the worker's scope (`ScopeMethods.java:69` reports `scopes.current(caller)`), so the new worker.md sentence would be false. | Yes. | **Fixed.** `scopes` reports the caller's acting base when the call carries `scope`. |
| M5 | A: a fake-SDK test cannot prove Claude Code applies `updatedInput` to MCP tool calls; return `permissionDecision: 'allow'` with it. | Partly: `PreToolUseHookSpecificOutput` has both fields (`sdk.d.ts:3038-3046`); the minds run `bypassPermissions` or `dontAsk` with `mcp__almighty__*` allowed (`mind.ts:132-148`). | **Fixed.** The hook returns `allow` with `updatedInput`; one real-CLI check through the `trial-server` skill goes with the PR (a worker's `build` lands in its scope). |
| M6 | A: details: `withFor` adds `for` only to tools with effects (and `act` in the compact profile); `Tools.route` must strip `scope` from every tool or the unknown-argument check rejects it; `scope` must stay in stored params so a confirmed call re-runs in the same scope. | Yes (`Tools.java:54, 113, 154-175, 574`). | **Fixed** in A's server part and tests. |
| M7 | B: (a) a rule hold already produces `work.held` (`Rule.java:449` -> `GmCommand.java:350-364`), so calling a helper at both gives two notes per hold; (b) "the server acted unasked" was really a list of call sites and missed some (bot program ends, scope budget); one routing point on `system` keeps it true by construction; (c) the note's authority was contradictory: it should carry nobody (`Gate.Actor.FLOOR`), as the confirmation outcome note does (`Decisions.java:75`). | Yes, all three. | **Fixed.** One listener in `Minds` on `system` routes events with `scope` and `unasked: true` to the owning live mind; the source marks the property; `rule.held` stays unmarked (one note per hold via `work.held`); bot/program removals by the server are marked; budget holds stay on `system` (the mind is held and could not read a note); the note carries `Gate.Actor.FLOOR` through the existing note path. Tests extended (one note per hold, failed job). |
| M8 | C: the proposed hint and base text put quotas in the wrong file: `[quotas]` and `[defaults]` are in `policy.toml` (`Policy.java:158, 354`), not `settings.toml`. | Yes. | **Fixed.** The hint and the base sentence name the files only and make no claim about which key lives where; search finds keys. |

## Minor

| Finding | Resolution |
|---|---|
| `Caller.worker` (`X-Almighty-Worker`, `Bridge.java:64`) is prior art the PR must name; a per-subagent identity should also key the call rate. | **Named** in A with why it cannot carry a subagent (one MCP connection, shared headers; the subagent's identity exists only in the host's hooks, which change tool input). Per-subagent call rate: **not done** here (no failure in this game came from rates); noted as a possible follow-up. |
| A field on `Caller` would carry the scope into a script's own calls, where a second thread-local would not. | **Adopted.** The per-call scope becomes a `Caller` component (`ScriptCalls` captures the caller, so job 272's polls would have acted in the worker's scope and been fenced by its stop). GameTest added. |
| Ending a worker's scope from the host's task stream (`mind.ts:378`) would catch more ways a subagent ends; and the host must stop with the mind's own token, since a stop by the host agent reaches another mind and interrupts it (`Minds.java:741-750`). | **Token: adopted.** Task stream: **not adopted**; it cannot tell a stop from a normal finish, and a normal finish must leave the worker's rules running (worker.md's own rule). `TaskStop` and the whole-mind stop are the two ways a worker is stopped; both are covered. |
| For minds with a shell, curl is the common bridge path, so the curl limit applies more than stated. | **Measured instead of assumed:** the four workers made 661 bridge calls through the tools and 0 by curl; the mind's own curl calls need no stamp. The limit stays documented beside the code. |
| D: actor equality also dedups actors elsewhere (notes into a mind); test that path; keep the real-name fix either way. | **Adopted** in D's tests. |
| G: `whole` is a voice check under another name; measure whether `quiet_s = 0` plus the host's existing folding of lines into a running turn suffices. | **Adopted.** Checked: the host pushes lines into a running session (`mind.ts:229`); the game had 0 merges in 55 lines. G is now a default change (`quiet_s` 3 -> 0), the owner's lever stays, no flag; the next game's analysis counts near-simultaneous lines. |
| C: searching table folders (`effects/`, `datapacks/`) on the bridge thread is unbounded; cap it. | **Adopted:** `MAX_FOUND` plus a per-file size bound. |
| B lists failed jobs but had no test for them. | **Adopted:** a GameTest for a failed job with nobody waiting, and for `done`/cancelled jobs giving no note. |

## Criteria and O5
The reviewer found A-F mechanism, not mode policy, after the fixes; G borderline (now a default, not a mechanism); E
mostly instructions; the O5 drop justified (built-in bar for jobs with progress exists, `/bossbar` is reachable through
`command`, the facts are readable and become correct per worker with A). No item was found to duplicate an existing
primitive after the changes above.
