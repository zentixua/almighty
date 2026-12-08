# Command line

[`mcp/almighty.py`](https://github.com/zentixua/almighty/blob/main/mcp/almighty.py) calls the bridge from a terminal:
one method at a time, every event stream as JSON lines, and a stdio MCP relay for apps that cannot speak HTTP. Agent
apps that speak Streamable HTTP need none of it: they connect to `/mcp` directly ([Bridge API](bridge-api.md#mcp)).

## Install

The script needs [uv](https://docs.astral.sh/uv/), which brings Python 3.11 or later and the script's one dependency
(`httpx`) by itself. Run it from a clone of the repository, or download the single file:

```sh
uv run mcp/almighty.py call status
```

## Environment

| Variable | Default | What it is |
|---|---|---|
| `ALMIGHTY_URL` | `http://127.0.0.1:25650` | The bridge's address, without `/rpc` or `/mcp` |
| `ALMIGHTY_TOKEN` | none | The agent token |
| `ALMIGHTY_TOKEN_FILE` | none | A file holding the token, read when `ALMIGHTY_TOKEN` is not set |

A token comes from `/almighty agent add <name>` in the server console, which writes it to
`config/almighty/agents/<name>.token`; the default agent's is `config/almighty/token`
([Tokens for your own code](bridge-api.md#tokens-for-your-own-code)). With `ALMIGHTY_TOKEN_FILE`, a 401 makes the
script read the file once more, so a token replaced with `/almighty revoke` is picked up without a restart.

```sh
export ALMIGHTY_TOKEN_FILE=/path/to/server/config/almighty/agents/ci.token
```

The script ignores proxy settings in the environment.

## Commands

### call

```text
uv run mcp/almighty.py call <method> [params] [--png <file>]
```

Calls one method ([Methods](methods.md)) with its parameters as a JSON object (default `{}`) and prints the result
as indented JSON. A result with a picture needs `--png`: the picture is written to that file, and the printed result
names it under `png`. An error prints `gm: <code>: <message>` to standard error and exits with status 1. When the
bridge answers 503 `busy`, the call is retried up to three times, half a second apart and doubling.

```sh
uv run mcp/almighty.py call status
uv run mcp/almighty.py call players
uv run mcp/almighty.py call command '{"commands": ["time set day", "weather clear"]}'
uv run mcp/almighty.py call map '{"center": [0, 0], "size": 256}' --png map.png
uv run mcp/almighty.py call changes '{"limit": 5}'
```

### follow

```text
uv run mcp/almighty.py follow [--from-start]
```

Prints every event of every stream, one JSON line per event, until stopped. It starts from now; `--from-start` reads
from the oldest event the server still keeps. When the bridge is unreachable it prints a `bridge_down` line, keeps
trying, and prints `bridge_up` when it is back; when the server reports events dropped from its memory before they
were read, a `dropped` line gives their count. The cursor survives a server restart.

```sh
uv run mcp/almighty.py follow | grep '"stream": "chat"'
```

### mcp

```text
uv run mcp/almighty.py mcp
```

A stdio MCP server for apps that only start MCP servers as processes: it passes each JSON-RPC line from standard
input to the bridge's `/mcp` and writes the answer to standard output. The tools and their descriptions come from the
mod, as over HTTP. An app's entry looks like this:

```json
{"mcpServers": {"almighty": {"command": "uv", "args": ["run", "/path/to/almighty/mcp/almighty.py", "mcp"], "env": {"ALMIGHTY_TOKEN_FILE": "/path/to/token"}}}}
```

## See also

- [Bridge API](bridge-api.md)
- [Methods](methods.md)
- [Scripts, CI and headless runs](../connect/headless.md)
