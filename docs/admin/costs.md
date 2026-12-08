# Control what it costs

English · [Русский](../ru/admin/costs.md)

What running a game master costs, and how to cap it: how you pay for the model, budgets, models and voice. For the
server owner.

## What you pay for

| What | Who bills you | How it grows |
|---|---|---|
| Almighty, the GM host and the plugin | Nobody: free and open source | — |
| The model behind the game master | Anthropic or your cloud provider for the GM host; the app's maker for your own agent app | With what players ask and how long the game master works |
| Voice | ElevenLabs, on your key | With the minutes players speak |
| The machines | Your host | With players and minds ([Performance](performance.md)) |

Quiet players and an empty server cost no model usage: a mind works only when someone talks to it or a game runs.

## Choose how to pay for the model

The GM host's minds are Claude Code processes and sign in as Claude Code does for the user the host runs as:

| Pay with | Do this |
|---|---|
| API credits ([Claude Console](https://platform.claude.com)) | Create a key and set `ANTHROPIC_API_KEY` |
| Your Claude subscription (Pro, Max, Team, Enterprise) | `claude setup-token` once and set `CLAUDE_CODE_OAUTH_TOKEN`, or `claude login` as the host's user (not under the systemd unit) |
| Amazon Bedrock, Google Vertex AI, Microsoft Foundry | Claude Code's own variables, such as `CLAUDE_CODE_USE_BEDROCK=1` |

An API key in the environment wins over a subscription token. `--check` and the host's first log line say which one
the minds use. A subscription has its own usage limits and terms. Where each goes:
[Credentials](../install/gm-host.md#credentials).

## Set a budget

1. Cap the whole host: `budget_usd_per_hour` in `host.toml` (US dollars over a sliding hour, every mind together; `0`,
   the default, is none). Once reached, no new turn starts, background helpers are stopped, and players whose lines
   wait read "\<name> has used its budget for now · you are #\<n> in line". Their lines go in once the last hour's
   spend falls below the cap. A restart does not reset it.
2. Cap each player: `minds.person_budget_usd` in `config/almighty-common.toml` (`0`, the default, is none) is what one
   person's companion mind may spend in total, with everything it opens, not per hour. Past it their lines wait.
3. Restart the host after changing `host.toml`; `minds.person_budget_usd` applies to companions opened after the
   change (an open companion keeps the cap it opened with).

The host counts the US dollars Claude Code reports for each model call. Your own agent app has no budget in Almighty:
set limits with its maker.

## Choose models

- Players' companion minds use the host's `default_model` (`opus`) and `effort` (`low`). Set
  `default_model = "sonnet"` or `"haiku"` in `host.toml` for a cheaper model.
- A mind the game master opens for a game may name its own model (`opus`, `sonnet` or `haiku`) and effort (`low`,
  `medium`, `high`, `xhigh` or `max`).
- `[models]` maps each name to the model id Claude Code starts with (Opus, Sonnet and Haiku 5.5 by default); a full
  model id in `default_model` is used as it is.
- Long work goes to the background `worker` helper of the Almighty plugin (Opus at medium effort), so the conversation
  stays free to answer; it is paid like the mind that started it.

Every key: [GM host settings](../reference/gm-host.md).

## Cap voice

ElevenLabs bills your key by audio time ([Voice](../features/voice.md#set-it-up)). `voice.server_minutes_per_day`
(600) caps the whole server's speech in any 24 hours and `voice.player_minutes_per_hour` (60) each player's
([Configuration](../reference/configuration.md)). `/almighty voice key clear` in the server console turns voice off.

## Check that it works

`/almighty minds` in the console shows what each mind spent. In the project's live measurement, 10 players talking to
Opus minds at low effort for 20 minutes cost about $4.

See also: [Install the GM host](../install/gm-host.md) · [GM host settings](../reference/gm-host.md) ·
[Performance](performance.md) · [Voice](../features/voice.md)
