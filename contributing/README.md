# Contributing material

Material for people and agents who work on Almighty, not for server owners or players: it is not part of the public
docs (`docs/`) and nothing there links here. Start with [AGENTS.md](../AGENTS.md) (the rules every contributor
follows) and [CONTRIBUTING.md](../CONTRIBUTING.md) (building, tests, pull requests).

| Path | What it is for |
|---|---|
| [vision.md](vision.md) | The product vision every feature, design and release is judged against |
| [architecture/](architecture/) | How each area works, in full: one page per area, every bridge method |
| [agent-bots.md](agent-bots.md) | Bot players and vision, read in full before changing them |
| [design/](design/) | Decision records ([decisions-1.0.md](design/decisions-1.0.md), [general-tools.md](design/general-tools.md), [resource-pack-hosting.md](design/resource-pack-hosting.md)) |
| [docs-style.md](docs-style.md) | How the public docs are organised, named and written; the docs rules of a pull request |
| [docs-templates/](docs-templates/) | A template per page type |
| [archive/](archive/) | Superseded documents kept for their references (the earlier vision checklist) |

## Source layout

| Path | What |
|---|---|
| `src/main/java/ua/zentix/almighty/` | The mod: one source for every Minecraft version and loader |
| `src/main/java/.../neoforge/`, `.../fabric/` | The loader entry points; everything else is plain Java and vanilla Minecraft |
| `src/main/java/.../compat/` | Optional mod support, loaded only when that mod is installed |
| `src/test/`, `src/devtest/` | Unit tests and GameTests |
| `versions/<version>-<loader>/` | One build node per Minecraft version and loader ([Stonecutter](https://stonecutter.kikugie.dev/)) |
| `src/main/resources/assets/almighty/mcp/tools.json` | The MCP tools agents see; `docs/reference/tools.md` is generated from it |
| `src/main/resources/data/almighty/almighty/notes/` | The notes shipped in the jar; `plugin/almighty/skills/` is generated from them |
| `mcp/almighty.py` | Optional command line and stdio MCP relay |
| `mcp/gm/host/` | The GM host: one Claude Code session per mind the mod opens (Agent SDK, TypeScript) |
| `tools/live/` | The live measurement: real Claude Code sessions through the host on a trial server with bot players |
| `plugin/almighty/` | The Almighty plugin (game master skills) for Claude Code, Codex, Cursor and VS Code |

`.claude/rules/` lists the known pitfalls of each area, Minecraft version and loader.
