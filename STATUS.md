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
- The host's `PreToolUse` `updatedInput` path was tested against the SDK's hook types and fakes only, not against a real Claude Code CLI session.
- Nothing public was done, and no live server was touched.
