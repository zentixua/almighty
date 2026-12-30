# Docs style

How the public docs (`docs/`) are organised, named and written, and what a pull request owes them. The design behind
it was approved on 08.12.2026 (docs-as-code, readable on GitHub now, buildable into a site later from the same files).

## Where pages live

- `docs/` holds only public pages and their images. Contributor and internal material lives in `contributing/`,
  store sources and the brand kit in `publish/`.
- English pages are at `docs/<path>.md`, their Russian twins at `docs/ru/<path>.md`: same file names, same folders.
  The root keeps `README.md` and `README.ru.md`.
- English only: developer pages (`docs/develop/`) and the generated agent tool list (`docs/reference/tools.md`).
  They have no Russian page; Russian pages link them with "(на английском)".
- Every folder's index is its `README.md`, with a table "Page | What it is for" in reading order. `docs/README.md`
  lists the sections.
- Section order (docs home and the future site's sidebar): Getting started (`start/`) · Installation (`install/`) ·
  Connect an agent (`connect/`) · For players (`players/`) · Features (`features/`) · Server administration
  (`admin/`) · Reference (`reference/`) · Help (`help/`) · Release notes (`releases/`) · For developers (`develop/`).
  Russian names: Начало работы · Установка · Подключение агента · Игрокам · Возможности · Администрирование ·
  Справочник · Помощь · Список изменений · Разработчикам.
- One fact, one page. The requirements table lives in `install/README.md`; other copies are generated blocks. A
  key's meaning lives in its reference row; feature pages repeat only their own keys, linked.

## Page types

Each page is one type (Diátaxis inside, ordinary section names outside) and starts from its template in
[docs-templates/](docs-templates/):

| Type | Template | For |
|---|---|---|
| Tutorial | [tutorial.md](docs-templates/tutorial.md) | One path a newcomer follows start to finish (quick start, first session) |
| How-to | [how-to.md](docs-templates/how-to.md) | One task for someone who knows what they want (install, update, a permission task) |
| Feature | [feature.md](docs-templates/feature.md) | What one feature area gives the server, who may use it, its settings and limits |
| Reference | [reference.md](docs-templates/reference.md) | Every command, key, node, file or error, facts only |
| Troubleshooting entry | [troubleshooting-entry.md](docs-templates/troubleshooting-entry.md) | One symptom, its cause and the fix |
| Connect-an-app | [connect-app.md](docs-templates/connect-app.md) | Connecting one agent app |
| Release notes | [release-notes.md](docs-templates/release-notes.md) | One version, and `unreleased.md` |

Every page starts the same way, with no YAML front matter (GitHub renders it as a table; the site takes the title
from the H1):

```markdown
# <Title>

English · [Русский](../ru/<path>.md)

<One or two sentences: what this page lets you do or explains, and for whom.>
```

The Russian twin's line is `[English](../../<path>.md) · Русский`. English-only pages have no language line.
Tutorials and install pages end with "Next: …"; other pages with "See also" (at most five links). No hand-written
breadcrumbs or previous/next links: GitHub shows the path, a site generates both.

## Naming

- Folders and files: lowercase English kebab-case nouns, identical in both languages.
- Titles and headings: sentence case. How-to and install titles are imperative ("Install the GM host"); reference and
  explanation titles are noun phrases ("Commands", "How permissions work"). One H1, the title; no skipped levels.
- Headings that are linked from outside (commands, keys, nodes, errors) are the code name itself (`### /gm restore`,
  ``### `bridge.port` ``), so the anchor is the same in English and Russian. Troubleshooting and FAQ headings are the
  symptom or question in each language; whatever links them (code, forms) links each language, and CI checks both.

## Words

- Plain, direct and in the second person ("you"), present tense, short sentences. Say what is true now: change history
  belongs in the release notes only.
- Every claim about the mod is true of the code: check numbers, defaults and messages against the source.
- Fixed terms, in English and Russian, as the game itself says them (`en_us.json`, `ru_ru.json`):

| English | Russian |
|---|---|
| game master | ведущий |
| mind | разум |
| GM host | хост ведущего |
| agent | агент |
| owner | владелец |
| undo | откат (the action: отменить) |
| bridge | мост |
| sign-in | вход |
| rights, permissions | права |
| preset | пресет |
| zone | зона |
| quota | квота |
| land claim | приват |
| profile | профиль |
| companion (mind) | компаньон |
| bot | бот |
| ticket (of a player's message) | талон (a chunk ticket stays тикет) |
| note (a text in `notes/`) | памятка (release notes: заметки к выпуску) |
| script, rule | скрипт, правило |
| journal, audit log | журнал, журнал аудита |

`reference/glossary.md` (both languages) defines each term once it exists.

## Formatting

- GitHub alerts (`> [!NOTE]`, `> [!WARNING]`) for notes on one Minecraft version or loader and for dangers; GitHub
  and VitePress both render them. Node differences are inline notes or a "Versions" column, never a separate page set.
- Fenced code blocks name their language (`sh`, `toml`, `json`, `text`). Commands, keys, paths and placeholders go in
  backticks; a placeholder in prose outside code is written `\<name>` (a bare `<name>` is swallowed as HTML).
- Lines up to 120 characters. Inline HTML only in the root READMEs.
- Numbers in code and settings use a decimal point; game text uses `Locale.ROOT` (AGENTS.md).
- Diagrams are Mermaid inside Markdown (GitHub renders it, the text translates and diffs).

## Links

- Within `docs/`, relative links (`../admin/hosting.md#ports`), so they resolve on any branch or tag. A Russian page
  links Russian twins.
- Links from `docs/` to files outside it (code, READMEs beside code) are absolute GitHub URLs: the published site has
  only `docs/`.
- Anything that ships with a release links the docs at its tag (`blob/v<version>/docs/...`): release notes, store
  pages (`store.py` writes the URLs) and links in the jar (`ua.zentix.almighty.Docs.url`: the release build passes
  `-Pdocs_ref=v<version>`, every other build links `main`). `main` documents the next release.
- A link from the mod names its page in the lang files (a `*.page` key: the anchor differs per language) or in a
  `Docs.url("<page>")` literal; `docs_check.py` resolves both, and every `blob/main/` URL in `src/`, `mcp/`, `plugin/`,
  `.github/` and the store descriptions, to a file and its heading.
- Facts the build holds are generated, not typed: the requirements table (`versions/<node>/gradle.properties`) and
  the host's Node.js (`mcp/gm/host/package.json`) sit between `<!-- generated:<name> -->` and `<!-- /generated -->`;
  `python3 scripts/docs_blocks.py` rewrites them after a bump.
- Page paths may change freely until 1.0.0; after it, a moved page leaves a one-line "Moved to …" page for one release.

## Images

- `docs/images/<page>-<what>.png`; a variant with Russian text is `<name>.ru.png` beside it.
- PNG screenshots of the game in English, default resource pack, GUI scale 2, no other mods' interface; at most
  1600 px wide and 300 KB (CI); alt text always (CI); no text drawn on images.
- A pull request that changes what a screenshot shows retakes it. Store galleries use these files; one copy of each
  image.

## Translation

English is the source. The same pull request updates the Russian twin, by the same author, agent or human; Artem
reviews Russian when he wants, and nobody waits for it. A missing Russian page fails CI: the Russian docs never fall
back to English silently. A third language would be a new `docs/<lang>/` folder and one line in the check.

## A pull request and the docs

A change that alters what an owner, a player or an agent sees (a command, a setting, a default, a message, a right,
a requirement, a limit) updates in the same pull request the page that explains it and its reference row, in English
and Russian, and adds one line to `docs/releases/unreleased.md` and its Russian twin. A pull request with no visible
change says `Changelog: none` in its body; one into a branch other than `main` writes its line in its body, for the pull
request that brings that branch into `main`; a docs fix in one language only says `Docs-twin: none`. The reviewer reads
the docs diff against the code diff: a visible change with no docs change, or a page that now states something
false, blocks.

## What CI checks

The `docs` workflow ([`.github/workflows/docs.yml`](../.github/workflows/docs.yml)) on every pull request:

- links and `#anchors` in every Markdown file resolve (lychee, offline, [`lychee.toml`](../lychee.toml));
- Markdown lint ([`.markdownlint-cli2.jsonc`](../.markdownlint-cli2.jsonc));
- [`scripts/docs_check.py`](../scripts/docs_check.py): English and Russian twins exist, have the language line, the
  same structure (headings per level, table rows, code blocks, images) and link the same pages; no Cyrillic in English
  pages, Russian text in Russian ones; every page listed in its folder's `README.md` (or the nearest one above it),
  no relative link from `docs/` to outside it; image size; generated blocks current
  ([`scripts/docs_blocks.py`](../scripts/docs_blocks.py)); links from code resolve, file and anchor; with `--pr`, both
  twins changed together and the changelog line present;
- external links once a week, reported as an issue.

The build workflow checks the generated files (`gen_tools_md.py --check`, `export_skills.py --check`,
`store.py --check`). Unit tests check the reference against the code (`ReferenceCoverageTest`: every setting with its
default, every permission node with its default role, every `policy.toml` key; `GmReferenceGameTests`: every
command in the server's command tree). Not checkable: whether the prose is true and the translation faithful. The
review round reads the pages against the diff.

## Adding a page

1. Pick its type and folder; copy the template.
2. Write the English page, then its Russian twin at the same path under `docs/ru/`.
3. Add a row to the folder's `README.md` table in both languages, and link the page from where readers need it.
4. Run `python3 scripts/docs_check.py`, the docs checker's tests (`python3 -m unittest discover -s scripts/tests`) and,
   if you have them, lychee and markdownlint-cli2 with the repository's configs.
