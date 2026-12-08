# Get help

English · [Русский](../ru/help/getting-help.md)

Where to ask a question or report a bug, which logs to attach, and what to remove from them first. Almighty is made by
one maintainer in spare time: there is no paid support and no promised response time.

## Look it up first

1. [Troubleshooting](troubleshooting.md), by the message or symptom you see.
2. [FAQ](faq.md).
3. The [docs home](../README.md).

## Ask a question

Open an issue with the [Question form](https://github.com/zentixua/almighty/issues/new?template=question.yml): what
you want to do, what you read or tried, and your versions if they matter. The repository has no Discussions; questions
go there.

## Report a bug

A bug is something that does not work as the docs say, or a crash. Search the
[issues](https://github.com/zentixua/almighty/issues) first, then open the
[Bug report form](https://github.com/zentixua/almighty/issues/new?template=bug.yml). It asks for:

- the jar's file name (`almighty-<version>+<mc>-<loader>.jar`), and the Minecraft, loader and Java versions;
- the agent app and its version, or the GM host's release;
- the docs page you followed, if any;
- the steps: what you, a player or the agent did, what you expected and what happened;
- other mods, and whether it also happens with only Almighty and the loader;
- the complete server log.

A wrong or missing docs page has its own
[Docs problem form](https://github.com/zentixua/almighty/issues/new?template=docs.yml).

## Get the logs

| Log | Where |
|---|---|
| The server's log | `logs/latest.log` in the server folder, complete |
| A crash | The newest file in `crash-reports/` |
| What the agents did | `/almighty log` in the console (the latest 10 entries, up to 100: `/almighty log 100`) |
| The GM host as a service | `journalctl -u almighty-gm-host` |
| The GM host's events | `host.jsonl` in its `state_dir` |

Upload long logs to a paste service such as [mclo.gs](https://mclo.gs), made for Minecraft logs, and put the link in
the form.

## Remove secrets before you post

Never post:

- the contents of `config/almighty/token`, `config/almighty/agents/`, `config/almighty/oauth/` or
  `config/almighty/voice.key`;
- API keys and tokens: `ANTHROPIC_API_KEY`, `CLAUDE_CODE_OAUTH_TOKEN`, `/etc/almighty/host.env`, your ElevenLabs key;
- private addresses and host names you do not want public.

The mod never writes a token to its logs, but check what your own scripts and apps print.

## Report a vulnerability

Never in a public issue: follow [SECURITY.md](https://github.com/zentixua/almighty/blob/main/SECURITY.md).

See also: [Troubleshooting](troubleshooting.md) · [FAQ](faq.md)
