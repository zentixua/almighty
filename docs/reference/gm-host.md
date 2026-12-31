# GM host settings

English · [Русский](../ru/reference/gm-host.md)

Every setting of the GM host: the keys of `host.toml`, the environment variables that set some of them, and the
command's flags. Installing it: [Install the GM host](../install/gm-host.md).

## Command

```sh
almighty-gm-host [--server <server folder> | --config <host.toml>] [--check]
```

[One command](../install/gm-host.md#start-it-with-one-command) downloads and runs it, and takes the same flags. In a
folder the package is installed into: `npx almighty-gm-host`; in a clone: `node dist/src/main.js` in `mcp/gm/host`.

- `--config` names the settings file (TOML, or the same keys in a `.json` file), as does `ALMIGHTY_HOST_CONFIG`. Then
  nothing is asked and nothing saved.
- Without it the host uses this user's own settings, `~/.almighty-gm-host/host.toml` and the API key in `host.env`
  beside it. The first run writes them: it takes the server from the current folder, or from `--server`, and asks for
  what neither that folder nor the environment gives. Run for another server than the saved one, it stops.
- Without a terminal it asks nothing: it stops and names what is missing. With the token in the environment and nothing
  saved, it runs on the environment and the defaults below.

`--check` checks the bridge, the host protocol, the base instruction, the plugin, a test box and
the credential, names anything missing with its fix, and exits without a model call. On Windows and
macOS, which have no boxes, it says so and only names the credential.

## `host.toml`

Only `token_file` has to be set, and the first run does that. `host.example.toml` holds the keys most owners look at. A
key the host does not know, or no longer, is named at the start and in `--check` and does nothing; a wrong value of a
key it knows stops the start, and the message names it.

| Key | Environment | Default | Description |
|---|---|---|---|
| `url` | `ALMIGHTY_URL` | `http://127.0.0.1:25650` | The bridge. Over TLS (`https://`) it must present a certificate Node.js trusts (`NODE_EXTRA_CA_CERTS` for your own CA). |
| `token_file` | `ALMIGHTY_TOKEN_FILE` (or the token itself in `ALMIGHTY_TOKEN`) | none | The host agent's token, the server's `config/almighty/token`. |
| `state_dir` | `ALMIGHTY_HOST_STATE_DIR` | `~/.local/state/almighty-gm-host` | The state file, the log and each mind's folder ([Files](files.md#the-gm-host)). Keep it on a local disk. |
| `max_live` | `ALMIGHTY_HOST_MAX_LIVE` | `8` | Live Claude Code processes at once (0: no cap); past it the idlest mind is parked. |
| `budget_usd_per_hour` | `ALMIGHTY_HOST_BUDGET_USD_PER_HOUR` | `0` (none) | US dollars every mind together may spend over a sliding hour. |
| `plugin_dir` | `ALMIGHTY_HOST_PLUGIN_DIR` | the one that came with the host | The Almighty plugin. |
| `effort` | | `low` | For a mind the server names no effort for. Measured on conversations with the default model; re-measured when that model changes. |
| `time_zone` | | the machine's | The clock in what minds read. |
| `poll_wait_s` | | `25` | How long one poll of the bridge waits, in seconds. |
| `model_limit_pause_s` | | `30` | Pause after the model provider's rate limit when it gives no reset time, in seconds. With a reset time the host waits until then and players are told how long. |
| `stub_claude` | | `0` | Test runs only: every mind is a stub that answers after this many ms, with no model. Never on a server people play on. |
| `isolation` | | `box` | `box`: a box per mind where one can be built (Linux), elsewhere only the bridge; `none`: no boxes, the full toolset only for minds holding `engine`. |
| `[workspace] mem_mb`, `disk_mb` | | `1024`, `2048` | One box's memory and folder caps, in MiB (0: none). |
| `[workspace] domains` | | `[]` (any public host) | With the `web` right: the hosts a box may reach, also through the model's provider (web search is not limited by it). |
| `[workspace] deny_read`, `read_only` | | `[]` | More paths no box may read; folders outside the system's program folders that a box may read (a box has its own temp folder, so one in the machine's `/tmp` goes here too; `/tmp/claude` always stays closed). |
| `[claude_code]` | | `fallbackModel = ["sonnet", "opus"]`, `autoCompactWindow = 200000` | Claude Code's own settings for every mind ([below](#claude_code)). |

### `[claude_code]`

Any key of [Claude Code's settings](https://code.claude.com/docs/en/settings-reference), under its own name, reaches
every mind, with and without a box. A settings file (`~/.claude/settings.json`) does not: that one is for your own
work.

```toml
[claude_code]
fallbackModel = ["sonnet", "haiku"]
```

| Key | Default here | Description |
|---|---|---|
| `fallbackModel` | `["sonnet", "opus"]` | The models that answer, in this order, while a mind's own is overloaded or missing: up to three aliases or full ids, `[]` for none. A mind's own model in the list is passed over. A stand-in acts with all the rights of the mind, so a much weaker model is a risk of mistakes in the world. |
| `autoCompactWindow` | `200000` | How long a conversation may grow, in tokens, before Claude Code shortens it to a summary, which it does a little earlier, at about 167,000. Each answer reads the whole conversation again, so a longer one costs more; a shorter one is summed up more often, and whoever writes meanwhile waits about a minute. Write a whole number of at least `100000`: anything else is passed over without a word, and a conversation in a box then grows to almost a million tokens. |
| `model` | Claude Code's | The model of a mind the server names none for. An `ANTHROPIC_MODEL` in the host's environment wins over it. |
| `cleanupPeriodDays` | `30` | Days a closed mind's transcripts are kept. Minds without a box keep theirs in this user's `~/.claude/`, where Claude Code applies it to every transcript, your own too. |

No secret belongs in this table: boxed minds get it too. The host keeps some keys to itself and says at start and in
`--check` which of yours it does not use, and why: `env` and everything that makes credentials (`apiKeyHelper` and the
like; set variables in the host's environment), `permissions`, `sandbox`, `hooks`, `disableAllHooks`,
`crossSessionInbound`, `remoteControlAtStartup`, `autoUploadSessions`, `allowedMcpServers`, `deniedMcpServers`,
`managedMcpServers`, `enabledPlugins`, `pluginConfigs`, `extraKnownMarketplaces`, `additionalMarketplaces`, `agent`,
`autoMemoryEnabled` and `effortLevel` (use `effort`). A value Claude Code cannot read is left out alone, and the
host says there, and in its log, what applies instead. A key it does not know has no effect, and Claude Code does not
say so.

## Credentials

Not settings, but read from the host's environment: `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN`,
`CLAUDE_CODE_OAUTH_TOKEN`, a cloud provider's variables such as `CLAUDE_CODE_USE_BEDROCK=1`, or the user's
`claude auth login` ([Credentials](../install/gm-host.md#credentials)).

## Models

You need not set anything. Minds run on Claude Code's default model, which moves on to new models by itself. While it is
overloaded or missing, Sonnet answers for Opus and Opus for Sonnet. What most owners choose is the [`effort`](#hosttoml).

[Which model is the default](https://code.claude.com/docs/en/model-config#default-model-setting) depends on how you pay.
With an API key or a `claude auth login` it is Opus today. With a token from `claude setup-token` it is Sonnet, because
Claude Code cannot see the plan behind such a token. If you want Opus there, write `model = "opus"` in `[claude_code]`.

To choose the models yourself, name a family (`opus`, `sonnet`, `haiku`: always its newest model) or an exact model id:

```toml
[claude_code]
model = "opus"
fallbackModel = ["sonnet", "haiku"]
```

The game master may open a mind on another model; that name goes to Claude Code as it is, and one it refuses is reported
to the game master on the `system` stream.

### Helpers and limits

Everything else is Claude Code's too, through its own [variables](https://code.claude.com/docs/en/env-vars) in the host's
environment. Those for models, requests and limits reach boxed minds as well. The ones owners ask about:

| What | How |
|---|---|
| One model for the background `worker` (Opus by default) and every other helper; a fork of a mind keeps the mind's | `CLAUDE_CODE_SUBAGENT_MODEL` together with `CLAUDE_CODE_SUBAGENT_MODEL_FORCE=1` |
| Another effort (`medium`) or compaction size (120,000 tokens) for the `worker` | Copy the plugin, change `agents/worker.md` in the copy and name the copy in `plugin_dir`; an update of the host does not touch it |
| Limits on helpers at once, turns, retries, answer length | `CLAUDE_CODE_MAX_CONCURRENT_SUBAGENTS`, `CLAUDE_CODE_MAX_TURNS`, `CLAUDE_CODE_MAX_RETRIES`, `CLAUDE_CODE_MAX_OUTPUT_TOKENS` |
| A written task list for long work, off on newer models | `CLAUDE_CODE_ENABLE_TODO_TOOLS=1` |
| With an API key, a conversation cached through pauses of up to an hour, for dearer cache writes | `CLAUDE_CODE_PROMPT_CACHE_TTL=1h` (a subscription has this by itself) |
| Headers for a gateway | `ANTHROPIC_CUSTOM_HEADERS` |

See also: [Install the GM host](../install/gm-host.md) · [Game master mode](../features/game-master.md)
