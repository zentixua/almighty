# game-1207-build: status

Every item of the game 07.12 proposal is merged into main.

| PR | Item | What changed |
|---|---|---|
| #648 | D, E, G | No fixed wait for lines; one person is one actor whatever their label; the script ship form |
| #649 | C | File search covers the owner's tables, and the root names them |
| #650 | B | Notes nobody asked for reach the mind; a job's end reaches whoever awaits it |
| #651 | F | The eye view draws framed maps |
| #652 | A | Each subagent's calls act in a scope of their own, and stopping the subagent stops its work |
| #653 | D (test) | A GameTest for the label of the owner-confirmed re-run |
| #647 | tracking PR | Holds only the start marker; closed without merge |

Final main: `c6a5e0890c0278054dddb7b1d7c27d94b1f94cfb`

How each PR was checked:
- `./gradlew :1.21.1-neoforge:build` and the GameTests passed locally (328 tests at the end).
- CI "Сборка и тесты" was green on every node before each merge.
- Each PR had one review round by the `reviewer` subagent.

The proposal folder (`docs/proposals/game-1207/`) was never on main; it lives only on branch
`claude/game-1207-proposal`, so there was nothing to remove. Each mechanism is described in its architecture page:
scopes.md, minds.md, documents.md and bots-compat-voice.md.

## Incoming archive

The update is on zentixua/test, branch `almighty-incoming-1207`:
- `almighty-1207-update.zip` holds the 1.21.1-neoforge jar, the changed host and plugin files, INSTALL.md and SHA256SUMS.
- `INSTALL.md` covers the in-place update over 1d65f79: replace the files, rebuild the host, restart the server and host, keep all configs and state, and set `[minds] quiet_s = 0` by hand.

## Needs Artem's word / not done

- No live measurement and no paid model runs.
- Nothing public was done, and no live server was touched.

## Real-CLI check of item A (design.en.md A, review M5): passed

The check ran on a local trial server (`tools/live/server.py`, NeoForge 1.21.1, loopback only), with the real GM host (built from main `c6a5e08`) and a real Claude Code CLI. One mind (`probe`) ran on Haiku at low effort, and its `almighty:worker` subagent also ran on Haiku.

1. The driver said one line to `mind/probe`. The mind started the worker in the background, and the worker called `build` (one stone block) and `rule add` (`probe-rule`). Neither call named a scope.
2. Both landed in the worker's own scope below the mind's:
   - build job 1: `scope: mind:probe/worker-acb31655`, done, changed 1;
   - rule `probe-rule`: `scope: mind:probe/worker-acb31655`.

   So Claude Code applied the host's `PreToolUse` `updatedInput` to the subagent's MCP calls.
3. A second line asked the mind to `TaskStop` the worker. The host logged `subagent_scope_stopped` for agent `acb31655634250212` and scope `mind:probe/worker-acb31655`. After that, `scopes` showed `mind:probe/worker-acb31655` as `state: stopped, stopped_by: mind:probe, items: {}`, and `probe-rule` was gone.

Cost: the mind reported $0.0127. With a first attempt that broke on a driver bug after the mind's first turn, the total was a few cents. No fix was needed, the host is unchanged, and the Incoming archive stays as it is.
