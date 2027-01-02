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

The GM host's [first run](../install/gm-host.md#start-it-with-one-command) asks for an API key or takes Claude Code's
own sign-in. Its minds are Claude Code processes and sign in as Claude Code does for the user the host runs as:

| Pay with | Do this |
|---|---|
| API credits ([Claude Console](https://platform.claude.com)) | Create a key and set `ANTHROPIC_API_KEY` |
| Your Claude subscription (Pro, Max, Team, Enterprise) | `claude setup-token` once and set `CLAUDE_CODE_OAUTH_TOKEN`, or `claude auth login` as the host's user (not under the systemd unit) |
| Amazon Bedrock, Google Vertex AI, Microsoft Foundry | Claude Code's own variables, such as `CLAUDE_CODE_USE_BEDROCK=1` |

An API key in the environment wins over a subscription token. `--check` and the host's first log line say which one
the minds use. A subscription has its own usage limits and terms. Where each goes:
[Credentials](../install/gm-host.md#credentials).

## Set a budget

1. Cap the whole host: `budget_usd_per_hour` in `host.toml` (US dollars over a sliding hour, every mind together; `0` is
   none). The first run asks for it and suggests 5; a `host.toml` without it has none. Once reached, no new turn starts,
   background helpers are stopped, and players whose lines wait read "\<name> has used its budget for now · you are
   #\<n> in line". Their lines go in once the last hour's spend falls below the cap. A restart does not reset it.
2. Cap each player: `minds.person_budget_usd` in `config/almighty-common.toml` (`0`, the default, is none) is what one
   person's companion mind may spend in total, with everything it opens, not per hour. Past it their lines wait.
3. Restart the host after changing `host.toml`; `minds.person_budget_usd` applies to companions opened after the
   change (an open companion keeps the cap it opened with).

The host counts the US dollars Claude Code reports for each model call. Your own agent app has no budget in Almighty:
set limits with its maker.

## Choose models

- Players' companion minds run on Claude Code's default model at the host's `effort` (`low`). For a cheaper model, name
  one in `host.toml`: `model = "sonnet"` (or `haiku`, or a full model id) in
  [`[claude_code]`](../reference/gm-host.md#models).
- A mind the game master opens for a game may name its own model (an alias such as `sonnet`, or a full model id) and
  effort (`low`, `medium`, `high`, `xhigh` or `max`).
- Long work goes to the background, so the conversation stays free to answer. The mind chooses the helper: a fork of
  itself (a copy that knows the whole conversation, on the mind's own model and effort), the `worker` of the Almighty
  plugin (Opus at medium effort) or one of Claude Code's own. All are paid like the mind that started them. For
  another model of the `worker` set `CLAUDE_CODE_SUBAGENT_MODEL` and `CLAUDE_CODE_SUBAGENT_MODEL_FORCE=1`; a fork
  always keeps the mind's.
- While a mind's model is overloaded, Sonnet answers for it, or Opus where that is Sonnet; you may name others or none
  ([`fallbackModel`](../reference/gm-host.md#claude_code)).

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
