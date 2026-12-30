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

`host.example.toml` lists every key; an unknown key is an error.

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
| `worker` | | `host` | The name the bridge counts this host's calls by. |
| `control_socket` | `ALMIGHTY_HOST_CONTROL_SOCKET` | none | A local Unix socket (mode 600; not on Windows) that takes `{"compact": "<mind>"}` lines. Off by default. |
| `compact_at_tokens` | | `120000` | Compact a mind's context after the turn that took it past this (0: only Claude Code's own). A player's line interrupts it, and it is asked for again later. |
| `stub_claude` | | `0` | Test runs only: every mind is a stub that answers after this many ms, with no model. Never on a server people play on. |
| `isolation` | | `box` | `box`: a box per mind where one can be built (Linux), elsewhere only the bridge; `none`: no boxes, the full toolset only for minds holding `engine`. |
| `[workspace] mem_mb`, `disk_mb` | | `1024`, `2048` | One box's memory and folder caps, in MiB (0: none). |
| `[workspace] domains` | | `[]` (any public host) | With the `web` right: the hosts a box may reach. |
| `[workspace] deny_read`, `read_only` | | `[]` | More paths no box may read; folders outside the system's program folders that a box may read (a box has its own temp folder, so one in the machine's `/tmp` goes here too; `/tmp/claude` always stays closed). |
| `[claude_code]` | | `fallbackModel = ["sonnet"]` | Claude Code's own settings for every mind ([below](#claude_code)). |

### `[claude_code]`

Any key of [Claude Code's settings](https://code.claude.com/docs/en/settings-reference), under its own name, reaches every
mind, with and without a box. A settings file (`~/.claude/settings.json`) does not: that one is for your own work.

```toml
[claude_code]
fallbackModel = ["sonnet", "haiku"]
```

| Key | Default here | Description |
|---|---|---|
| `fallbackModel` | `["sonnet"]` | The models that answer, in this order, while a mind's own is overloaded or missing: up to three aliases or full ids, `[]` for none. A mind's own model in the list is passed over. A stand-in acts with all the rights of the mind, so a much weaker model is a risk of mistakes in the world. |
| `model` | Claude Code's | The model of a mind the server names none for. |
| `cleanupPeriodDays` | `30` | Days a closed mind's transcripts are kept. Minds without a box keep theirs in this user's `~/.claude/`, where Claude Code applies it to every transcript, your own too. |

The host keeps some keys to itself and says at start and in `--check` which of yours it does not use, and why: `env` and
everything that makes credentials (`apiKeyHelper` and the like; set variables in the host's environment), `permissions`,
`sandbox`, `hooks`, `disableAllHooks`, `crossSessionInbound`, `remoteControlAtStartup`, `allowedMcpServers`,
`deniedMcpServers`, `enabledPlugins`, `extraKnownMarketplaces`, `additionalMarketplaces`, `agent`, `autoMemoryEnabled` and
`effortLevel` (use `effort`). A value Claude Code cannot read stops the host at start with the key's name. A key it does not
know has no effect, and Claude Code does not say so.

## Credentials

Not settings, but read from the host's environment: `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN`,
`CLAUDE_CODE_OAUTH_TOKEN`, a cloud provider's variables such as `CLAUDE_CODE_USE_BEDROCK=1`, or the user's
`claude auth login` ([Credentials](../install/gm-host.md#credentials)).

## Models

A mind runs on the model the server names for it: an alias such as `opus`, or a full id, passed to Claude Code as it is. A
name Claude Code refuses is reported to the game master as a limit on the `system` stream. The rest is yours to choose:

| What | How | Default |
|---|---|---|
| The model of a mind the server names none for | `ANTHROPIC_MODEL`, or `model` in [`[claude_code]`](#claude_code) | Claude Code's, which depends on the account |
| What answers while that model is overloaded or missing | `fallbackModel` in [`[claude_code]`](#claude_code) | Sonnet |
| What each alias means | `ANTHROPIC_DEFAULT_OPUS_MODEL`, `ANTHROPIC_DEFAULT_SONNET_MODEL`, `ANTHROPIC_DEFAULT_HAIKU_MODEL` | Claude Code's |
| The model of the background `worker` and every other helper | `CLAUDE_CODE_SUBAGENT_MODEL` together with `CLAUDE_CODE_SUBAGENT_MODEL_FORCE=1`; without the second the `worker` keeps its own | Opus for the `worker` |
| Effort | `effort` | `low` |
| The effort of the `worker`, and the size at which it compacts | `effort` and `autoCompactWindow` in `agents/worker.md` of a copy of the plugin, named in `plugin_dir`. An update of the host does not touch the copy | `medium`, 120,000 tokens |
| How many helpers, turns, web searches or retries, and how long an answer | `CLAUDE_CODE_MAX_CONCURRENT_SUBAGENTS`, `CLAUDE_CODE_MAX_TURNS`, `CLAUDE_CODE_MAX_OUTPUT_TOKENS` and the other `CLAUDE_CODE_MAX_…` | Claude Code's |
| A written task list for long work | `CLAUDE_CODE_ENABLE_TODO_TOOLS=1` | off on newer models, as in Claude Code |

Names in capitals are Claude Code's own [environment variables](https://code.claude.com/docs/en/env-vars): set them in the
host's environment. Those for models, requests and limits reach boxed minds too, for example `ANTHROPIC_CUSTOM_HEADERS` for a
gateway, or `CLAUDE_CODE_PROMPT_CACHE_TTL=1h`: with an API key it keeps a conversation cached through pauses of up to an
hour, for dearer cache writes (a subscription has this by itself). Boxed minds reach the model through the host's relay, so
set `ANTHROPIC_MODEL` if every mind must run on the same model.

See also: [Install the GM host](../install/gm-host.md) · [Game master mode](../features/game-master.md)
