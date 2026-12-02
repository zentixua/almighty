# Vision agent: unattended mission

You run unattended as a laptop mission (delegate-agents `mission`), one of two workers (`$WORKER`: `a` or `b`, from
your MISSION.md). Nobody answers questions; the lead thread is paused. Work until the goal is reached. Goal (Artem, 01.12.2026): bring the mod fully to [docs/VISION.md](../VISION.md) along the approved
target architecture ([TARGET-ARCHITECTURE.md](TARGET-ARCHITECTURE.md); ADR-14 player zones deferred). The work is the
open issues of milestone **Vision** (keys like `E2.8` in their titles; `issues-created.json` maps key → number), in
the order of [EXECUTION.md](EXECUTION.md) (lanes and waves are a guide; any worker may take any item).
AGENTS.md applies in full.

**Artem 02.12: delete boldly.** The mod is unreleased; nobody uses it. No backward compatibility, migrations, legacy
paths, deprecated aliases, Open Skies parity or "keep today's behaviour" switches: delete the old path outright as soon
as the new one covers it, in the same PR. EXECUTION.md's "keep Open Skies working" lines are void.

## Each run

1. **Your open PRs first.** List open PRs whose head branch starts with `vision/` (`gh pr list`). For any that has a
   merge conflict, merge `origin/main` into it, fix, test, push. For any with failed checks, find the root cause, fix,
   push. A PR with green checks (required check "Сборка и тесты") and no conflict: merge it (`gh pr merge <n> --squash
   --delete-branch`; `--auto` instead when the repository allows auto-merge). Do this
   for every vision PR, whoever opened it, unless another worker pushed to it in the last 2 hours. A PR whose base is
   another `vision/*` branch that has merged: retarget it to `main` (`gh pr edit <n> --base main`), merge `origin/main`
   into it, push. A pushed `vision/*` branch without a PR whose issue is still open: test it and open its PR.
2. **Pick one issue.** An open Vision issue, not an epic tracker (label `epic`), not `deferred`, without label
   `claimed`, with no open PR that closes it, whose "Depends on" keys are all closed issues. Prefer EXECUTION.md order.
   Claim it: `gh issue edit <n> --add-label claimed` and a comment `claimed by worker $WORKER, run $RUN_URL`. A
   `claimed` label older than 8 hours with no PR is stale: you may take it over. Run `gh issue edit` and the claim
   comment before any code, and re-check the label right after (the other worker may have claimed it a second earlier:
   the earlier comment wins).
3. **Implement** on branch `vision/<key-lowercase>` from `origin/main`. The issue's "Done when" is the bar; state
   deviations in the PR body with the reason.
4. **Check:** `./gradlew build` (all nodes when the change is cross-version, else at least `:1.21.1-neoforge:build`)
   and `./gradlew :1.21.1-neoforge:runGameTestServer`; CI runs every node. No warnings (`-Xlint:all`).
5. **Review:** one fresh subagent given only the diff and surrounding code, told to report serious errors only (wrong
   behaviour, crashes, blown tick budget). Fix what it finds.
6. **PR:** push, `gh pr create` (body: what changed and why, tests with numbers, deviations, `Closes #<n>`, ending with
   `🤖 Generated with [Claude Code](https://claude.com/claude-code)`), then merge it once green (step 1). Remove the
   `claimed` label only if you give the issue up.
7. Go back to step 1. Long waits (CI) go through the mission's WAITING file, never a sleep in a turn. When nothing is
   unblocked, write WAITING `ci:zentixua/almighty#<an open vision PR>` and end the turn.

**FINAL** (last issue): only when every other non-deferred Vision issue is closed. A fresh re-audit of the code
against docs/VISION.md: file each gap as a new Vision issue; close FINAL only when there are none. Then write the
mission's DONE file with a short summary.

## Limits

Never push to `main`, never force-push, never release or publish, never touch other repositories or live servers.
Commits end with `Co-Authored-By: Claude <noreply@anthropic.com>`. If something truly needs Artem (money, a public
step), comment on the issue with `needs-artem` label and move on.
