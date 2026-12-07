# game-1206-fixes status

Updated 2026-12-07T00:38:36Z.

## Merged
- #625 B3 measured TPS (status tps/tps_60s, lag guard)
- #626 B8 one reply is one message
- #627 B11 + B12 confirmation note "asked again"; forgery guard refuses the prompt shape (two security review rounds)
- #630 B1 + B9 default `for` for a mind serving one person; a mind's own rules/jobs/changes

## Open PRs
- #631 B2 script file IO refused + over_budget/script_overrun (review done, CI green; re-running CI after merging origin/main). Not changed: the 10 s owner script cap (needs Artem)
- #632 B15 skill example front matter (review done; CI pending)
- #633 B14 voice up to 2000 characters (review: nothing blocks; minor notes fixed: surrogate/control chars, long-ask GameTest)

## In progress
- B10 click refusals recorded (player stream, audit, note to the sending mind), default button life 60 min: coded, GameTest running
- B4(c) a batch refusal names the refused commands and the mod command that lowers the batch: coded
- next: B4(a) rights on mind.open, B6 host compaction

## Queue (OURS, by player impact)
B2 script time cap, B4 (rights statement on mind.open, lend grant, batch refusal names the command), B10 (click refusals recorded),
B14 voice cap, B6 host compaction, B15 skill example (compose_a_mode.md, base.md:114)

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
