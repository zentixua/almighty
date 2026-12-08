# Contributing to Almighty

Read the [guide](docs/README.md) and search the existing
[issues](https://github.com/zentixua/almighty/issues) before reporting a problem. Use the bug report form, include
the exact versions of Almighty, Minecraft, the loader and Java, the agent app you connected, the steps to reproduce,
and the complete server log. Remove tokens, private addresses and other personal data first: never post the contents
of `config/almighty/token`, `config/almighty/agents/` or `config/almighty/oauth/`.

## Building

Gradle runs on Java 25; each Minecraft version compiles with its own Java toolchain, which Gradle downloads.

```sh
git clone https://github.com/zentixua/almighty.git
cd almighty
./gradlew build                  # every version and loader: compile and unit tests
./gradlew :1.21.1-neoforge:build # one version and loader (versions/<version>-<loader>)
./gradlew runGameTestServer      # GameTests on a headless server
```

The jars are in `versions/<version>-<loader>/build/libs/`. The GM host is tested with
`npm ci && npm test` in `mcp/gm/host`, the live measurement's scores with
`python3 -m unittest discover -s tools/live/tests`.

One source tree serves every version: code that differs between versions sits in Stonecutter conditions, and the
committed source is the 1.21.1 NeoForge one. [docs/developers.md](docs/developers.md) gives an overview and the
bridge API; [AGENTS.md](AGENTS.md) holds the rules every contributor follows,
[contributing/architecture/](contributing/architecture/) explains the internals and every bridge method, and
`.claude/rules/` lists the
known pitfalls of each area.

## Changes

- Keep a pull request to one change, and describe what an owner, a player or an agent will see.
- Use what vanilla, the loader or an established library already provides before writing your own; a new
  mechanism names the standard it replaces and why ([AGENTS.md](AGENTS.md), Engineering standards).
- Code, comments, logs, commits and developer documentation are in English. Text for players and owners (the README,
  `docs/` with its Russian twin in `docs/ru/`, release notes, `en_us`/`ru_ru`) is in English and Russian, updated in the
  same pull request, with no
  mixing inside a file.
- A behaviour fix comes with a unit test or GameTest; a promise in a tool description or the guide is held by one.
- Public text states what is true now: no change history outside `docs/releases/`.
- The plugin's `skills/` and `docs/reference/tools.md` are generated: edit the notes in
  `src/main/resources/data/almighty/almighty/notes/` and `assets/almighty/mcp/tools.json`, then run
  `python3 scripts/export_skills.py` and `python3 scripts/gen_tools_md.py`.
- CI builds and tests every version and loader; it must pass before merge.

Security problems go through [SECURITY.md](SECURITY.md), not a public issue.
