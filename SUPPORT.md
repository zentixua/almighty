# Getting help

Almighty is made by one maintainer in spare time; there is no paid support and no guaranteed response time. Most
answers are already written down, so look in this order:

1. **The docs:** [docs/README.md](docs/README.md) (Russian: [docs/ru/README.md](docs/ru/README.md)).
2. **Troubleshooting:** [docs/help/troubleshooting.md](docs/help/troubleshooting.md), by the message or symptom you
   see.
3. **FAQ:** [docs/help/faq.md](docs/help/faq.md).
4. **A question** the docs do not answer: open an issue with the
   [Question form](https://github.com/zentixua/almighty/issues/new?template=question.yml).
5. **A bug** (it does not work as the docs say, or the server crashes): search the
   [issues](https://github.com/zentixua/almighty/issues), then use the
   [Bug report form](https://github.com/zentixua/almighty/issues/new?template=bug.yml).
6. **A wrong or missing docs page:** the
   [Docs problem form](https://github.com/zentixua/almighty/issues/new?template=docs.yml).
7. **A vulnerability:** never in a public issue; follow [SECURITY.md](SECURITY.md).

## What a bug report needs

- The exact jar file name (`almighty-<version>+<mc>-<loader>.jar`), the loader and Java versions, the agent app and
  its version, or the GM host's release.
- The steps that lead to the problem: what you, a player or the agent did, what you expected and what happened.
- The complete server log, `logs/latest.log`, and the crash report from `crash-reports/` if the server crashed, on a
  paste service such as [mclo.gs](https://mclo.gs) (made for Minecraft logs). For the GM host, its event log
  `host.jsonl` in its `state_dir` and, when it runs as a service, `journalctl -u almighty-gm-host`. `/almighty log`
  in the console shows what the agents did recently.

Remove secrets before you post anything: never the contents of `config/almighty/token`, `config/almighty/agents/`,
`config/almighty/oauth/`, `config/almighty/voice.key`, API keys, or private addresses.
