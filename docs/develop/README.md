# For developers

Almighty is an HTTP bridge on the server: everything an agent does goes through it, and your own code can use it too.
Teach agents about your mod or datapack with notes and tags, call the bridge from a script or a program with an agent
token, follow the server's event streams, or write Groovy scripts and event rules by hand. Server owners need none of
this: the [docs home](../README.md) covers installing, connecting and configuring.

| Page | What it is for |
|---|---|
| [For mod and datapack authors](mod-authors.md) | Notes for agents, vehicles and buttons, rules on your events, effects of your commands, tags |
| [Bridge API](bridge-api.md) | `/mcp` and `/rpc`, sign-in and tokens, workers, idempotency, rate limits, errors |
| [Methods](methods.md) | Every `/rpc` method: parameters, results, the tool that reaches it, the right it needs |
| [Command line](cli.md) | `mcp/almighty.py`: one call, the event feed, the stdio MCP relay |
| [Scripts and rules](scripts.md) | Writing Groovy scripts and event rules by hand |

Building, testing and changing the mod itself:
[CONTRIBUTING.md](https://github.com/zentixua/almighty/blob/main/CONTRIBUTING.md).
