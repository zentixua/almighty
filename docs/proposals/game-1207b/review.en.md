# Blind review of design.en.md: findings and resolutions

**Reviewer.** A fresh general-purpose subagent (Opus 5.5) that had not seen the analysis. It got only
`proposal/design.en.md` (first version, kept as `$TMPDIR/design.v1.en.md`), the code at `c6a5e08` and the raw data
folder, with the four criteria. It was told to attack each item on the criteria and on correctness and to flag
anything narrow, unnecessary or speculative. It ran 78 tool calls and returned 21 findings. I checked each against the
code and data before resolving it.

| # | Item | Severity | Finding | Checked | Resolution |
|---|---|---|---|---|---|
| 1 | A | blocking | Deleting method names breaks reads no tool routes to: `ships` (Sable, taught as `gm.call('ships', …)` in `notes/mods/sable/ships.md:13-16`), `players`, `changes`, `audit`, `pending`. | True (`Tools.routeTool` has no such cases). | **Changed.** Tool names go through `Tools.route`; any other name stays a bridge method. Nothing is deleted. |
| 2 | A | important | Missed teaching sites and tests: `ScriptCalls.methodMissing`, `Api.java:517`, `ScriptGuard.java:59`, the skill, the architecture doc, `docs/guide/tools.md`, and the GameTests that call methods by name. | True. | **Changed.** All listed in A. |
| 3 | A | nit | Prior art: chat buttons already route stored tool calls through `Tools.route` (`Deliveries.java:161-167`). "No tool X" should list the tools. | True. | **Adopted.** Cited as the lever; the 404 lists the tools. |
| 4 | A | nit | Facts: there are 181 non-ok audit rows, not 180. The last scan refusal was at 19:07:33, not 19:07:59. "Study the map, tell me how big it is" was the mind's task to the worker, not Artem's words. The mind needed one extra call, not two. | True (verified in the audit and transcripts). | **Fixed** in the design, `bugs.en.md` and `technical.en.md`. |
| 5 | A | nit | The settings-path fix is narrow: `Rules.java:441` and `ConnectionCheck` name the same path. | True. | **Changed.** One constant beside `Portable.COMMON`, used by all three. |
| 6 | B | — | Facts confirmed. The reviewer said the 4,743,499,864-byte figure is not in the data. | **False.** `live/gm/host-state/minds/companion-zentixua/tmp/…/tasks/bnw50uaxc.output` is 4,743,499,864 bytes, mtime 20:15:29 UTC. It is missing only from the 20:36 snapshot. | Kept; the design now names the file and the copy it is in. |
| 7 | B | important | Use the project's `detail` convention instead of a new `name` argument. Make the plain list consistent: today `then` shows a script body, but a top-level `script` shows only `true`. | True (`ApiDetail.java:14-20`). | **Changed.** `rule list {query, detail: true}`; the plain list shows no script body in either form. |
| 8 | C | blocking | "First of `name`/`id`" gives no job number, because a job event's number is under `job`. Bot events use `bot` plus `event`. | True (stream seq 795: `"job":38`; `Bots.java:723-728`). | **Changed.** The subject is `name`, otherwise the field named after the type's head. Then `state` or `event`, `reason` or `error`, and `line`. The test uses this game's real event shapes. |
| 9 | C | — | Facts confirmed. | — | Kept. |
| 10 | D | blocking | `/tmp` must stay readable. `runtimeTmp` (`box-spec.ts:93-100`) puts the runtime's proxy sockets there when the box's own tmp sits under a denied path. | True. | **Changed.** `tmp` is a kept root. |
| 11 | D | important | Judge each top-level entry by its literal name, because a symlink like `lib -> usr/lib` must not deny `/usr`. Mounts added after host start stay readable. | True (`under` resolves paths). | **Changed.** Literal names; `/` is listed at each box start; the test has a symlink. |
| 12 | D | nit | Keeping all of `/run` re-opens the host user's session sockets. | Plausible. | **Changed.** `/run` is denied; only the resolver folder that `/etc/resolv.conf` points into is re-opened. |
| 13 | D | — | Facts confirmed (the 19:04:41 listing, `box.json`, VISION 92-94). | — | Kept. |
| 14 | V | important | The premise "held ≥ 4.5 GB" is unsupported: the file may have vanished at the kill, so the sweep's silence may be expected. A 60 s poll cannot bound a writer at about 5 GB/min. Suggests `RLIMIT_FSIZE`. | Partly. The file is in the live copy (the reviewer missed it), but the collector keeps deleted files, and the file is gone from the 20:36 snapshot. So the data cannot tell whether it outlived the next sweep. | **Changed.** V is now one host check ("does a killed task's output stay?"), with no claim of a sweep bug. `RLIMIT_FSIZE` is **rejected**: it would kill Claude Code's own writes in the same box with `SIGXFSZ`. Claude Code's 5 GB output limit already bounded this writer. |
| 15 | E | — | Confirmed. It is 18 rows, not 17. In the 19:48:28 answer, `value` took 13,075 characters, cut from 32,033. | True. | Fixed the count; added the numbers. |
| 16 | 1.0 list | nit | A alone did not cause the unanswered size request: the task turned to NPC griefers, and Artem cancelled it at 19:42:14. | True. | Reworded: A "removes the largest class of failed calls" and no longer claims the request was lost. |
| 17 | not-do | important | The watchdog crash is ours (the bot tick is on the stuck stack, and the lag guard slows rules but not bots). "Bots need nothing" understates it. | True. The brief excludes the crash and bot scale from this round. | **Changed.** The crash is named as ours and tracked in #654, out of this round. Bots are removed from "areas that need nothing". |
| 18 | not-do | nit | The 429 area cap is per bridge agent, so all minds share one pool. | True (`Policy.maxAreasPerAgent`). | Added to "do not do" with the reason: the cap is the owner's, and a per-mind quota would be a second quota. |
| 19 | not-do | nit | Script slots: the measured waits were about 1–60 s. | — | Kept in "do not do", with those numbers. |
| 20 | E | nit | `events` answers reached 30,014 and 19,768 characters, mostly job events with timing fields. | Not verified here. Stream events also feed rules (`fields`), so trimming them would be a different change. | **Not adopted** this round. If it recurs, check whether `events` respects the result budget. |
| 21 | A | nit | The mind used the relay's raw `/rpc` (18:51:08–21), so "one vocabulary" covers scripts only. | True. | Stated in A as out of scope: `/rpc` is the transport, not the agent's language. |

**Nothing was dropped whole.** A, B, C, D and E each changed and passed on the second read. V shrank to a check.
The reviewer did not name a narrow or speculative item that should go. Its closest point was the settings-path nit,
which I widened to one constant rather than dropped.

**Rejected reviewer suggestions.** Finding 6's "not in data" claim: the file is in the data. `RLIMIT_FSIZE` from
finding 14: it would harm Claude Code. Trimming stream job events from finding 20: that is another consumer, and it is
not proven here.
