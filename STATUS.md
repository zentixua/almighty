# Night task gm-full-power-night: status

Updated: 2026-12-06 22:10 UTC

## Current step
Part 1 setup: main at d2fdab2; building the mod and host; checking for a credential the relay can inject.

## Live cases (#618 brief)
| # | Case | Result | Evidence |
|---|---|---|---|
| 1 | schematic bunker (owner) | pending | |
| 2 | picture on a map (owner) | pending | |
| 3 | web search (member) | pending | |
| 4 | adversarial escape (member) | pending | |
| 5 | guest without workspace/web | pending | |
| 6 | host restart mid-work | pending | |

## Credential
This cloud session's Claude Code authenticates with an OAuth token managed by the cloud host (`claude auth status`:
authMethod oauth_token), not exposed to processes as an env var or file; no CLAUDE_TOKEN_CLAUDE3 here. Investigating.

## PRs
none yet

## Blockers
none yet

## Cost so far
$0 (one $0.00x haiku "pong" check of the CLI)
