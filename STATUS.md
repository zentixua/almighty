# game-1206-fixes status

Updated 2026-12-07T00:07:56Z.

## Open PRs
- #625 B3: status tps and the lag guard read the measured tick rate: reviewed (no blockers), minor notes fixed, merged origin/main, CI pending
- #626 B8: one reply is one message (no ~50-character lines in base, say, worker): reviewed (no blockers), note fixed, CI pending
- #627 B11 + B12: confirmation note "asked again"; forgery guard refuses the prompt's shape, not the word: review found 2 blockers (§ codes and bracket-like letters let a forged [Almighty] pass); fixing

## In progress
- B1 + B9 (+ B10 sender part): default `for` binding for a mind serving one person; a mind's rules visible/removable by the mind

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
