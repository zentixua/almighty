# game-1206-fixes status

Updated 2026-12-07T01:20:39Z.

## Final report

### Merged PRs
- #625 B3 measured TPS (status `tps`/`tps_60s`; the lag guard reads the measured tick period)
- #626 B8 one reply is one message (base, say tool, worker; test against per-line character counts)
- #627 B11 + B12 confirmation note says "asked again"; the forgery guard refuses the prompt's shape, not the word
- #630 B1 + B9 default `for` for a mind serving one person (several persons: the refusal names them); a mind's own rules, jobs and changes stay its own
- #631 B2 script file IO refused (ScriptGuard); a run past its cap is said (`over_budget`, `script_overrun`)
- #632 B15 the shipped skill example has front matter (checked by FileTree.check in a test); base names the front matter
- #633 B14 spoken asks up to 2000 characters (the chat box's 256 no longer cuts voice)
- #634 B10 refused or expired button clicks are traced (player stream, audit, note to the sending mind); buttons live 60 min
- #635 B4 (a) `mind.open` returns `unasked` (role, lacking nodes, dropped, who can allow); (c) a batch refusal names the refused commands and the mod command that lowers the batch
- #636 B6 the GM host compacts a mind past `compact_at_tokens` (120000) after that turn

### Left for Artem (decisions, not repairs)
- B2: lowering the owner's 10 s script cap (the cap is the owner's setting; a run past it is now said).
- B4(b): lending a bounded grant to a mind by the person's click (a new consent-grant shape).
- B14: typed-input features (a 26.x dialog for long typed lines, merging /gm lines) are new features.
- B4: the rule that one unclassified mod command runs the whole batch at the player's own level is unchanged (now said in the refusal).
- B6: shortening `status`/`job` results behind a `detail` flag changes tool output for every agent; not done.

No paid model runs were made; the live measurement was not rerun for the base edits (B8, B15): the paper checks and tests only.

## Skipped / out of scope
- B5 MODEL (tools adequate; the time went into worker model steps).
- B7 MODEL for the stale boss bar; a task status line is an optional feature, not a repair.
- B13 Incoming side (zentixua/incoming) out of scope; memory "lesson" is MODEL.
- B15: unprefixed tool names UNCLEAR (skipped); sticky scope.open MODEL; failover: no fault; host plugins already fixed by #619.

## Log
- 2026-12-06T22:08:53Z waiting for bug list
- 2026-12-06T22:08:53Z ping received
- Build cost: JDK 25 had to be fetched (container has 21); one node build + unit tests ~4.5 min.
- 2026-12-07T00:07:56Z container restarted (~23:10-00:07 lost); resumed: B3 review fixes pushed, fixing #627 blockers, then merges, then B1+B9
- 2026-12-07T00:14:54Z merged #625, #626; opened #630 (B1+B9)
- 2026-12-07T00:21:08Z #627 and #630 review fixes pushed; next B2 (script time cap)
- 2026-12-07T00:29:40Z merged #627, #630; opened #631 #632 #633
- 2026-12-07T00:38:36Z #633 review fixes pushed; B10 and B4(c) coded
- 2026-12-07T00:54:41Z opened #634 (B10), #635 (B4), #636 (B6); review fixes pushed for #633 #634 #635; #631 CI re-run
- 2026-12-07T01:18:31Z merged #631 #632 #633 #634 #635; #636 review blocker (repeat compaction) fixed, CI running
- 2026-12-07T01:20:39Z merged #636. Done: every OURS item merged (#625 #626 #627 #630 #631 #632 #633 #634 #635 #636)
