# Fixes after the evening game of 2026-12-07 (b): design

The last fix round before Almighty 1.0. Every line reference is `origin/main` = `c6a5e08` (the build that ran the
game). Raw data: `/home/artem/fieldtest-2026-12-07b/2026-12-07b/` (server log times UTC+1; events, status, journals
UTC; all times below UTC). Revised after the blind review (`review.en.md`).

Criteria each item must pass (from the brief, `AGENTS.md`, `docs/VISION.md`):
1. A real problem of ours, seen in this game's data.
2. Universal and abstract: it widens or corrects a primitive that exists (World, Stream, Rule, Mind, File, Scope, the
   gate) or an instruction or tool description; no mechanism for one scenario (VISION principle 1).
3. Minimal: the smallest change that removes the root cause; deletes what it makes dead.
4. Held by a test.

The 07.12 round (#648–#653) is merged; where an item touches it, that is said.

---

## A. A script's `gm.call` takes the agent's tool calls

**What happened.** Agents write `gm.call` with what they know, the tool names and arguments; the server read them as
bridge methods:
- Worker a740's continent scan (jobs 28, 34, 35, 19:01:53–19:07:33) called `area.prepare` with `start`/`end`: 100 ×
  400 "Missing parameter from" (audit). The script's `try/catch` swallowed them and every ray read unloaded chunks.
  The continent's size, which the mind had asked the worker to report (18:59:50, after Artem's "карта реально
  огромная… континент… водой окружен", 18:59:42), was never reported; the task later turned to NPC griefers.
- 404 "No method": `scope.list` and `rule.list` (18:56:15), `bot.list` (18:57:39), `rule` (19:17:26), `area` (job 45,
  19:54:59).
- Silent wrong answer: `gm.call('status', [player: 'ZentixUA']).pos` was null (the method `status` ignores `player`);
  job 38 died on a NullPointerException at line 5 (19:47:49); one more `job` call to learn why.
- One more `area.prepare` 400 in the mind's strike script (job 46, 19:55:25).

106 of the audit's 181 calls that were not ok.

**Root cause.** Two vocabularies for one thing. `script/ScriptCalls.java:86-105` passes `method` and `params` straight
to `Dispatch.invoke`: bridge method names (`area.prepare`, `rules`, `scopes`, `bots`, `player`) with bridge parameter
names (`from`/`to`). The agent's tools are routed by `mcp/Tools.java:173` `route(name, args)`, which also checks
arguments (`.claude/rules/mcp-and-bridge.md`: the bridge ignores unknown parameters, so the checks live in
`Tools.route`). Our text teaches the method form: the `script` tool description, `notes/scripts_and_rules.md:14`
("calls any of your methods"), the `ScriptCalls.call` Javadoc (`gm.call('blocks', [from, to])`).

**Existing lever and prior art.** `Tools.route` is the one translator; chat buttons already store a tool call and
route it the same way (`act/Deliveries.java:161-167`, `ToolError` → 400).

**Fix.**
- `gm.call(name, args)`: when `name` is a tool, route it through `Tools.route` (as `Deliveries` does) and invoke the
  routed call; a `ToolError` becomes a `CallError` with the tool's own text. Tool names win where a tool and a method
  share a name (`status`, `bot`, `job`, `file`, `events`, `entities`, `command`, `build`, `say`).
- A name that is no tool stays a bridge method, unchanged: reads that have no tool (`ships` of the Sable module,
  `notes/mods/sable/ships.md:13-16`; `players`, `changes`, `audit`, `pending`) keep working. `script` stays refused.
- `Tools.java:329` "No tool X" and a script's 404 list the tool names, so `rule.list` points at `rule`.
- Text: the `script` tool description, the `ScriptCalls.call` Javadoc and `methodMissing` (`:113-127`), `Api.java:517`,
  `ScriptGuard.java:59`, `notes/scripts_and_rules.md`, `docs/architecture/scripts-and-rules.md`, `docs/guide/tools.md`
  teach the tool form; regenerate the skills (`export_skills.py`) and `gen_tools_md.py`.
- Tests that call a shared name in method form move to the tool form (`GmScopeGameTests:212`, `GmScriptGameTests:173,
  281`, `GmJournalGameTests:163`, `ScriptThreadsTest:45-56` as needed).
- Out of scope: the relay's raw `/rpc` (the mind used it once, 18:51:08–21, to edit settings) stays the method
  vocabulary; it is the transport, not the agent's language.

Nit folded in: three refusals name `config/almighty-common.toml` (`Bots.java:185`, `Rules.java:441`,
`ConnectionCheck`), while the agent's file tree calls it `settings.toml` (18:50:52, one extra `file search`). One
constant beside `Portable.COMMON` (`documents/Portable.java:63`) names the file as the agent sees it; the three use it.

**Criteria.** (1) 106 failed calls, one silent wrong answer, one task report lost. (2) One vocabulary for the agent
wherever it calls; reuses the router that buttons already use. (3) One call site; no new name. (4) Tests below.

**What players and owners see.** Scripts the GM writes work on the first try more often; a wrong call fails loudly
with the tool's own text.

**Test.** Unit or GameTest: `gm.call('area', [action:'prepare', start, end])` reaches `area.prepare` with
`from`/`to`; `gm.call('status', [player: <name>])` returns that player's position; `gm.call('status', [nonsense: 1])`
throws a `CallError` with the tool's text; `gm.call('rule.list')` throws a 404 that names `rule`; `gm.call('ships')`
still reaches the method. Promise: the `script` tool description.

---

## B. A rule can be read back whole

**What happened.** Three searches outside Almighty for the text of a rule's script:
- worker a740, 18:53:07–18:53:15, grep over the mind's folder and a sibling's transcript (`chaos-autopilot`);
- worker ae0c, 19:17:34–19:19:59, `grep -rl … /`, `find / …`, Python over transcripts, to slow chaos rules another
  worker wrote;
- the mind, 20:14:33–20:15:38, after `hud-display` was turned off for its budget: a Python search over its own folder
  that read its own growing output file (`tasks/bnw50uaxc.output`, 4,743,499,864 bytes in the live copy, written by
  20:15:29) until Claude Code killed it ("output file exceeded 5GB"); Artem's "стоп дары" (20:14:49) and "стоп удары"
  (20:15:13) waited 50 s and 26 s.

At 20:14:30 `rule list {query: "hud"}` answered rules 16, 15, 15: the turned-off `hud-display` twice.

**Root cause.**
- `rules/Rule.java:555` `out.addProperty("script", spec.scripts())` replaces the stored script text
  (`params.script`, `Rules.java:328`) with a boolean, while `when` and `then` are shown in full (`:556-557`, including
  a `{script}` inside `then`). No call returns a top-level script; the note says to fix a turned-off rule "and add it
  again" (`notes/scripts_and_rules.md:76-78`).
- `rules/Rules.java:627-631` lists `ordered` (which keeps turned-off rules: `Rule.turnOff`, `Rule.java:487-497`;
  `reorder`, `:960-964`), then every rule with `off != null` again.

**Existing lever.** `rule {action: "list", query}` and the project's `detail` convention for "concise by default, full
on request" (`ApiDetail.java:14-20`, used by `status` and `job`).

**Fix.**
- `rule {action: "list", query?, detail: true}`: each listed rule in full with its script text. Without `detail` a row
  says `script: true` and shows `then` without script bodies (one rule for both forms). Same rights filter as now.
- `Rules.describe`: delete the second loop (`:631`); a turned-off rule is listed once with `state: off` and `reason`.
- `notes/scripts_and_rules.md`: "a turned-off rule keeps its text: `rule list {query, detail: true}`; fix it and add
  it again under the same name".

**Criteria.** (1) Three searches, a blocked mind for 65 s, two stop requests delayed, a 4.7 GB file. (2) Widens the
Rule primitive's read with the project's own `detail`; no new action. (3) One flag, one deleted loop. (4) Test below.

**What players and owners see.** Fewer stalls when the GM repairs its rules; `rule list` counts right.

**Test.** Unit on `Rules` or GameTest: a rule added with a top-level `script`, turned off by budget, is listed once
with `state: off`; with `detail` its text comes back; without `detail` no script body appears for either form; a
non-admin does not see another creator's rule. Promise: the `rule` tool description.

---

## C. "The server changed your work on its own" names what it changed

**What happened.** "The server changed your work on its own (rule.off in mind:companion-zentixua/worker-a740dbe8:
203.8 ms over 20 ticks…)" (19:16:58); the mind: "I don't know yet which rule it was; most likely the NPC rule or the
autopilot" (19:17:15; it was `chaos-autopilot`). At 19:34:28 it forwarded "a rule in your scope" to a worker. At
19:47:49 "(job in mind:companion-zentixua/surprise-nuke)": the stream event (seq 795) carried `"job": 38, "state":
"failed", "error": "NullPointerException…", "line": 5`, the text none of it. (#650 of 07.12 made these notes arrive;
this makes them say what happened.)

**Root cause.** `mind/Minds.java:171-176` builds the text from `type`, `scope` and `reason` only; the host gives the
model the `text` (`mcp/gm/host/src/envelope.ts:65`).

**Fix.** The text is built from the event's own fields, with no per-type table: the subject is `name` if present,
else the field named after the type's head (`job` for `job`, `rule` for `rule.off`, `bot` for `bot`); then `state`
or `event`; then `reason` or `error`, and `line` if present. "… rule chaos-autopilot in …/worker-a740dbe8 off: 203.8
ms over 20 ticks", "… job 38 in …/surprise-nuke failed: NullPointerException … (line 5)".

**Criteria.** (1) Three notes, one wrong guess, one extra call. (2) Corrects an existing note from fields every event
already carries. (3) One method. (4) Test below.

**What players and owners see.** The GM reacts to a stopped rule or a failed job without asking around.

**Test.** Unit with the real shapes from this game: `rule.off` (stream seq 533 / 920), job (seq 795), a bot `left`
event (`Bots.java:723-728`): each text holds the subject, the state and the reason or error. Promise:
`docs/architecture/minds.md` (notes).

---

## D. A box reads only what it is given

**What happened.** Workers ran `find / -maxdepth 5 -type d -name region` (18:59:37), `find / -name latest.log -path
"*logs*"` (19:04:40), `grep -rl … /` (19:17:34), `grep -rl chaos_npc /home /srv /opt /var` (19:17:39). The second
listed `/srv/drop/upload/<user>/копия с ноутбука/Minecraft/{link,chill,GEXAworld}/logs/latest.log` and other
uploaded server backups. Only names were read this game; nothing would have stopped reading the files.

**Root cause.** `mcp/gm/host/src/box-spec.ts:116-136` `buildSpec` is a deny list: the host user's home, the host's
state, the owner's `[workspace] deny_read` and secret files (`box.ts:86-88`). Everything else (`/srv`, `/mnt`, `/opt`,
`/var`, `/media`, other servers) is readable. `docs/VISION.md` Limits (lines 92-94) promise "only its workspace, … no
host secrets, no other server"; `docs/architecture/harness.md:19-23` documents the shorter list.

**Existing lever.** The runtime's `deny_read` / `allow_read`; `allow_read` already re-opens the mind's folders and
`read_only` under a denied path; the start probe (`box.ts:252-275`) already proves secrets unreadable.

**Fix.** Turn the list around inside `buildSpec`'s input: at each box start, list `/` and deny every top-level entry
by its literal name except the roots a program needs (`usr`, `bin`, `sbin`, `lib*`, `etc`, `proc`, `dev`, `sys`,
`tmp`) and the DNS path `/etc/resolv.conf` points into (for example `/run/systemd/resolve`, re-opened under a denied
`/run`). A top-level symlink is judged by its own name, never its target, so a merged-usr link cannot deny `/usr`.
`/tmp` stays readable because the runtime's proxy sockets may live there (`runtimeTmp`, `box-spec.ts:93-100`). The
home and state denials, the mind's folders and `[workspace] read_only` stay as now. The probe also tries a path
under one denied root and refuses boxes if it can read it. Update `harness.md` and the config comment.

**Criteria.** (1) Other people's files listed by a worker; the VISION promise broken. (2) Same runtime and fields; the
boundary becomes "what is given", as VISION states. (3) One function and the probe. (4) Tests below.

**What players and owners see.** Owners: a mind cannot see other servers or uploads on the machine; a folder the GM
needs goes in `read_only`. Players: nothing.

**Test.** `test/box-spec.test.ts` with a fake `/` holding `srv`, `mnt`, `usr`, `etc`, `tmp`, `run` and a symlink
`lib -> usr/lib`: `srv`, `mnt`, `run` denied; `usr`, `etc`, `tmp`, `lib` kept; the resolver folder and the mind's
folders re-opened. The probe test: a readable path under a denied root fails the start. Promise: VISION Limits,
`harness.md`.

---

## E. The job list is concise, as its description says

**What happened.** `job` without an id: 19,897 characters (the mind, 19:48:28; cut by the 20 K budget from 32,033, 23
of 39 jobs shown), 18,755 (worker a740, 19:10:19), 12,713 (worker ae0c, 19:23:16). In the first, `value` took 13,075
characters (one a map of 1,531 NPCs by zone) and the same `undo_partial` sentence repeated in 18 rows. The tool
description says "An answer is concise: state, progress, change and errors".

**Root cause.** `ApiDetail.java:26` `JOB_DETAIL` removes only `dimension`, `from`, `to` from list rows (`:92-101`).

**Fix.** List rows also drop `value`, `output`, `undo_partial` and the `*_ms_max` timings; `job {id}` and `detail`
keep them. One list.

**Criteria.** (1) Three 13–20 K answers to a list. (2) Brings an answer in line with its own description. (3) One
list. (4) Test below.

**What players and owners see.** Nothing directly; the GM reads less and answers sooner.

**Test.** `ApiDetailTest`: a job row with `value` and `undo_partial` loses both in the list and keeps both by id.

---

## V. The disk cap: one check on the host, no change yet

**What happened.** The mind's Bash wrote 4,743,499,864 bytes into its `tmp` in about 65 s (20:14:33–20:15:29), more
than twice `[workspace] disk_mb = 2048`. `host.jsonl` has no `box_disk` event through 20:24:01. The file is in the
collector's live copy but not in the 20:36 snapshot, so it was deleted at some point; whether it stayed past the next
60 s sweep is not in the data.

**What the code says.** `mcp/gm/host/src/host.ts:557-595` sweeps every 60 s and stops a box over its cap
(`box.ts:364-378` sums `st.blocks * 512`; `test/host.test.ts:668-700`). If Claude Code deleted the file at its kill,
the sweep had at most one chance at it and its silence is expected; a poll cannot bound a writer at ~70 MB/s, and here
Claude Code's own 5 GB output limit did.

**Step.** On the host: does a killed Bash task's output file stay in `tasks/`? If it stays, the sweep failed and its
cause gets a fix and a test. If it goes, nothing to fix. A hard size limit in the box (`RLIMIT_FSIZE`) is not proposed:
it would hit Claude Code's own writes in the same box with `SIGXFSZ`.

---

## What would make 1.0 notably better

A, B and D. A removes the largest class of failed calls in this game (106 of 181 that were not ok). B removes the
reason agents searched the disk, the cause of the 65 s stall. D makes the VISION promise about the box true. C and E
are small; do them in the same round.

## What we deliberately do not do

- **A progress bar / HUD of active tasks** (Artem at 19:13:23, 19:13:57, 19:47:59). The mind composed one from a rule,
  `say` and the boss bar; it ran until the budget turned it off (19:18:48, 20:14:26), which is the budget doing its
  job. A built-in task HUD is one more mechanism beside `Status`, rules and commands (VISION principle 1). B makes the
  composed one repairable.
- **Script slots that free during `gm.sleep`** (11 "waiting" answers; job 8 held a slot 1,718 s; measured waits about
  1–60 s). `scripts.threads` is the owner's lever, and the notes already say a loop that waits is a `rule`.
- **A per-mind area cap.** The 46 × 429 "Agent gm holds 16 prepared areas" (one failed job 68, 20:06:37) are the
  bridge agent's pool, shared by every mind and worker of one host; the agents held areas they no longer needed. The
  limit is the owner's; per mind would be a second quota beside the one that exists.
- **A `file edit` action, capture of a mod command's async console output (spark, chunky), a longer voice limit than
  60 s**: by design or not ours.
- **Instruction changes for model choices** (a TNT stand-in for a nuke, strikes near the player, "how many kt"
  answered without checking, teleporting NPCs, a stop-word rule that wakes the mind on every word, held areas).
  `gm/base.md` ("Never pretend", line 98) and `worker.md` ("what failed and why") already say what would have
  prevented them.
- **The watchdog crash at 19:15:39 and bot or NPC scale**: ours (the bot tick is on the stuck stack, and the lag guard
  slows rules, not bots), tracked in issue #654 and excluded from this round by the brief.

## Areas that need nothing

Gate and rights (every refusal named who can allow it), journal and undo, chat and voice delivery (the lost reply at
19:16 was the crash), scopes (stop ended all work every time it was asked).
