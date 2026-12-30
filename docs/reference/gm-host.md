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
| `[workspace] domains` | | `[]` (any public host) | With the `web` right: the hosts a box may reach, also through the model's provider (web search is not limited by it). |
| `[workspace] deny_read`, `read_only` | | `[]` | More paths no box may read; folders outside the system's program folders that a box may read (a box has its own temp folder, so one in the machine's `/tmp` goes here too; `/tmp/claude` always stays closed). |

## Credentials

Not settings, but read from the host's environment: `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN`,
`CLAUDE_CODE_OAUTH_TOKEN`, a cloud provider's variables such as `CLAUDE_CODE_USE_BEDROCK=1`, or the user's
`claude auth login` ([Credentials](../install/gm-host.md#credentials)).

## Models

The host has no model setting. A mind the server names no model for runs on Claude Code's default model; a model the
server names (an alias such as `opus`, or a full id) goes to Claude Code as it is, and a name Claude Code refuses is
reported to the game master as a limit on the `system` stream. While a mind's model is overloaded or missing, Sonnet
answers for it; a mind already on Sonnet waits. To pin models, set Claude Code's own variables in the host's
environment, boxed minds included: `ANTHROPIC_MODEL` (the default model), `ANTHROPIC_DEFAULT_OPUS_MODEL`,
`ANTHROPIC_DEFAULT_SONNET_MODEL`, `ANTHROPIC_DEFAULT_HAIKU_MODEL` (what each alias means) and
`CLAUDE_CODE_SUBAGENT_MODEL` ([Claude Code model configuration](https://code.claude.com/docs/en/model-config)).
Claude Code's other variables for models and requests reach boxed minds the same way, for example
`CLAUDE_CODE_SUBAGENT_EFFORT`, `CLAUDE_CODE_MAX_CONTEXT_TOKENS`, `ANTHROPIC_CUSTOM_HEADERS` for a gateway, or
`CLAUDE_CODE_PROMPT_CACHE_TTL=1h`: with an API key it keeps a conversation cached through pauses of up to an hour, for
dearer cache writes (a subscription has this by itself).
Claude Code's default depends on the account it signs in with, and boxed minds reach the model through the host's
relay, so set `ANTHROPIC_MODEL` if every mind must run on the same model.

See also: [Install the GM host](../install/gm-host.md) · [Game master mode](../features/game-master.md)
