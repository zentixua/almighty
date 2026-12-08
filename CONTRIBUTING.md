# Contributing to Almighty

Questions, bug reports and where to look first: [SUPPORT.md](SUPPORT.md). Security problems go through
[SECURITY.md](SECURITY.md), not a public issue. Everyone here follows the [code of conduct](CODE_OF_CONDUCT.md).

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
committed source is the 1.21.1 NeoForge one. [contributing/](contributing/README.md) holds the source layout, the
internals of every area and the docs style; [AGENTS.md](AGENTS.md) holds the rules every contributor follows, and
`.claude/rules/` lists the known pitfalls of each area. The bridge API is in [docs/developers.md](docs/developers.md).

## Changes

- Keep a pull request to one change, and describe what an owner, a player or an agent will see.
- Use what vanilla, the loader or an established library already provides before writing your own; a new
  mechanism names the standard it replaces and why ([AGENTS.md](AGENTS.md), Engineering standards).
- Code, comments, logs, commits and developer documentation are in English. Text for players and owners (the README,
  `docs/` with its Russian twin in `docs/ru/`, release notes, `en_us`/`ru_ru`) is in English and Russian, updated in the
  same pull request, with no mixing inside a file.
- A behaviour fix comes with a unit test or GameTest; a promise in a tool description or the guide is held by one.
- Public text states what is true now: no change history outside `docs/releases/`.
- The plugin's `skills/` and `docs/reference/tools.md` are generated: edit the notes in
  `src/main/resources/data/almighty/almighty/notes/` and `assets/almighty/mcp/tools.json`, then run
  `python3 scripts/export_skills.py` and `python3 scripts/gen_tools_md.py`.
- CI builds and tests every version and loader; it must pass before merge.

## Documentation

- A change that alters what an owner, a player or an agent sees (a command, a setting, a default, a message, a right,
  a requirement, a limit) updates, in the same pull request, the page that explains it and its reference row in
  English and Russian, and adds one line to [docs/releases/unreleased.md](docs/releases/unreleased.md) and its Russian
  twin. A pull request with no visible change says `Changelog: none` in its body. The review treats a visible change
  without its docs, or a page that is now false, as blocking.
- English is the source; the same pull request updates the Russian twin at the same path under `docs/ru/`. A typo fixed
  in one language only says `Docs-twin: none` in the body.
- How pages are named, structured and written, with a template per page type:
  [contributing/docs-style.md](contributing/docs-style.md).
- CI (`docs.yml`) checks links and anchors, Markdown lint, the English and Russian twins and the changelog line
  (`python3 scripts/docs_check.py`, `--pr <base>` for a pull request).
