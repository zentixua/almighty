# Almighty: an AI game master's bridge to a Minecraft server (`almighty`)

These rules apply to every contributor, human or agent. This file is the always-loaded core; area detail loads on
demand (see "Where knowledge lives").

**The goal is [contributing/vision.md](contributing/vision.md)** (Artem, 01.12.2026): the product vision (idea, four layers,
principles, limits). Judge every feature, design and release against it. "VISION V<n>" in code and docs refers to the
earlier checklist in [contributing/archive/VISION-2026-11-30.md](contributing/archive/VISION-2026-11-30.md).

A server-side mod for Minecraft 1.21.1 (NeoForge), 26.1.2, 26.3 and 26.4.1 (NeoForge and Fabric) through which an AI agent, the game master
(GM), sees and acts in the world: an HTTP bridge on the server that also serves MCP itself (`/mcp`); `mcp/almighty.py`
is an optional CLI and stdio relay. No custom blocks, items or player-visible registry entries (the 26.x chunk ticket type aside): only tags under `almighty:` and data
under `data/<ns>/almighty/` (notes, effect tables, rights, profiles); one optional packet channel, `almighty:ui`, for
the optional client part (voice to the GM), which clients need not install. No dependencies on other mods: owners and
players install nothing beside the jar, and a compatibility module (`compat/<mod>`) loads only when that mod is
installed; libraries bundled inside the jar (Groovy, Adventure) are not such dependencies. Players see it as "An AI game
master for your Minecraft server" (README.md) and "An almighty AI for your Minecraft server" (README.ru.md).
Public repository https://github.com/zentixua/almighty; it runs on the Open Skies modpack server
(zentixua/open-skies-friends, `side = "server"`).

## Artem's rules

- **Artem** (GitHub zentixua, in game ZentixUA) is the author. Chat with him in Russian, briefly and to the point.
- **Languages.** Everything in the repository is English: code, comments, logs, rules, docs, tools, CI,
  commits, PRs; also text for owners and agents (settings, bridge errors, tool descriptions). English plus
  Russian only for what players need: the public docs (README, `docs/` and its Russian twin
  `docs/ru/`, release notes, store pages) and the mod's interface (`en_us`/`ru_ru`). No mixing inside one file.
- **Delete boldly.** The mod is in alpha: no legacy paths, migrations or backward compatibility. Replace, then delete
  what the new way makes dead (code, settings, docs, tests).
- **Mechanism, not policy** (VISION principle 1). Widen a general mechanism (a row in the rights table, a kind in the
  effect tables, a lever an agent already has) instead of adding a narrow special case for one scenario or mode.
  A new special case, where a general mechanism exists or could be widened, blocks a PR like a serious error; a lever onto one
  mod's content (`compat/`) and a guarded form of a primitive that names the error it prevents are none.
- **Quality over speed:** build, unit tests, GameTest and a diff review before delivery. Merge your own ready PR after
  green CI and one review round by a fresh agent that did not write the code (only serious errors block).
- **Public steps need Artem's own word:** GitHub releases, Modrinth, CurseForge, and anything posted outside this
  repository (videos, posts, public replies). Branches, PRs and merging our own PRs here are ours.
- `Locale.ROOT` for numbers in game text and commands (Artem's locale is Russian; `%.1f` would give a comma).
- End each commit message with your own agent's `Co-Authored-By:` line.

## The game master is stock Claude Code

**Trust it.** The game master is Claude Code with all its functions, but for those that are off for a written reason. We
give it tools (the world, the client) and understanding: where it is, how things here work, what it has. How to think,
wait, split work, settle things with other minds and answer is its own decision.

**Why.** Anthropic improves Claude Code with every update, and we get that for free; a layer of our own over it is
fragile and gets in its way. A capable model works out what to do from knowing how things work, also in cases nobody
foresaw; a rule helps only in the case it was written for. So explain the setup and the reason. What the server has to
guarantee whoever asks (rights, undo, its own stability) stays in code.

**When the game master did something wrong,** ask all three, in this order, before you change anything:

1. What did it not know, or what could it not do? Find it in the record of that moment, then add the understanding or
   repair the tool at its root. Understanding says how things are here and holds in every case (its base instruction, a
   note, a tool's description); a sentence that only answers this one complaint is a rule in disguise.
2. Does Claude Code do this by itself? Turn it on, before building anything, unless the reason it is off still holds. What
   is off, and why: [claude-code-parity](contributing/architecture/claude-code-parity.md).
3. Is it a weakness of Claude Code? Report it to Anthropic (a public step: Artem's word) and live with it.

**The sign:** if your fix needs fixes of its own, you are repairing the wrong place. Stop and go back to why.

The examples show how to think, not ready answers. In a new case reason the same way and find its own solution.

<examples>
<example>
Problem: the game master is busy and answers a player late.
Reasoning: what did it not know? That living people wait for it. Can Claude Code work and answer at the same time? Yes:
long work can go to the background. So no mechanism of ours is needed, and one, such as a second conversation that answers
in its place, would soon need others to keep the two in step.
Solution: explain this in its instructions. The wait that is left is fine.
</example>
<example>
Problem: two minds write to one player and disagree.
Reasoning: what did they not know? That both had heard the request, and that the player sees one name. Letting only one of
them write fails as soon as both should.
Solution: give them that knowledge. They settle it themselves.
</example>
<example>
Problem: a bot that was made bigger walks on the spot.
Reasoning: the game master did right and our tool failed: it knows only an ordinary player's body. An exception for big bots
would not help small ones.
Solution: the bot reads the body it really has, one rule for any size.
</example>
<example>
Problem: the speech service mixes up languages.
Reasoning: this is the provider's part, so what do they have for it? Their documentation names a setting: the list of
languages spoken. Hearing each line twice and comparing would be our guess in place of theirs.
Solution: use the setting, and report to them what it cannot do.
</example>
</examples>

## Engineering standards

**Build it the way an experienced, modern modding team would: on the standards the ecosystem already has, not on
home-made versions of them.**

- **Prior art first.** Before writing a mechanism, take the first that fits: (1) vanilla (Brigadier parse trees, `Component`
  codecs, `GameRules`, tags, data components, translation keys, `/dialog` on 26.x); (2) the loader's API; (3) a proven,
  maintained library bundled jar-in-jar (relocated when other mods may ship it, GPL-3.0-compatible licence, builds on every
  node: Adventure/MiniMessage for rich text, NightConfig for config on Fabric, Groovy's compiler customizers for script
  checks); (4) our own code, only when none fits.
- **Own code carries its reason.** A PR adding a mechanism that has an established equivalent names it and why it does
  not fit (missing on a node, licence, size, loads on the client, breaks a promise); the reason also goes in a comment beside the code (the PNG writer, the hand-written MCP endpoint). "It was
  quicker" is not a reason.
- **Meet players and owners where they are:** MiniMessage for styled text, vanilla command syntax and suggestions,
  permission nodes as LuckPerms reads them, TOML config beside other mods', lang files for every player-facing string, vanilla screens and
  dialogs.
- **Parse, do not pattern-match.** Commands, components, NBT, scripts and config are read with their real parser
  (Brigadier, `ComponentSerialization`, `TagParser`, the Groovy AST, NightConfig). A regex is for plain tokens (names, ids, numbers).
- **One mechanism per job.** Search for the helper that exists and extend it; no parallel versions of one thing (two text renderers, two selector checks). A class
  does one job; a file past about 500 lines or a method past one screen is a sign to split.
- **Dependencies are chosen, not collected:** active maintenance, a GPL-3.0-compatible licence, a version pinned in
  `gradle.properties`, every node building with its GameTests passing, the jar size noted in the PR. Prefer what
  Minecraft or the loader ship (Gson, Brigadier, DataFixerUpper codecs, SLF4J; NightConfig on NeoForge). One exception is
  source in our tree: `engine/`, Baritone's walking core (LGPL-3.0), because upstream ships only a client mod. Change it
  through `scripts/sync_baritone.py` (commit pinned there), never by hand; a file that says "Written for Almighty" is ours.
- **Conventional layout and tooling:** standard Gradle and Stonecutter structure, resources where the loader expects them,
  loader events instead of mixins where
  an event exists, a mixin only for a gap, its reason in the class comment.

## How we work

Task → branch → code → build and tests → PR → CI → one review round → merge.

- **Plan only large changes:** a few lines in the PR body: which existing path we use (vanilla, the loader, bridge
  code; a new one only with a reason) and what agents and players will see. Small changes go straight in.
- **Test invariants.** Anything expressible as a check (no synchronous chunk loads, no bot ticks without ready
  chunks, rules disabled on budget overrun) needs a unit test or GameTest, and every test supports a promise
  in a comment, tool description or README; what cannot be tested says so beside it.
- **One review round** by a fresh agent that did not write the code (in Claude Code: the `reviewer` subagent), from the diff and the surrounding code, not the PR
  body. Only serious errors block (wrong behavior, crashes, a blown tick budget, an unproven hard ban or cap, a new special case, a visible change without its docs); the author fixes the rest.
  The one exception: Dependabot's patch bumps of `@anthropic-ai/claude-agent-sdk` merge themselves on green CI (`.github/dependabot.yml`).
- **Docs and changelog in the same PR.** A change that alters what an owner, a player or an agent sees (a command, a
  setting, a default, a message, a right, a requirement, a limit) updates the page that explains it and its reference
  row, in English and Russian, and adds one line to `docs/releases/unreleased.md` and its Russian twin; a PR with no
  visible change says `Changelog: none` in its body, and one into a branch other than `main` writes its line in its body, for the
  PR that brings the branch into `main`. The reviewer reads the docs diff against the code diff: a visible
  change with no docs change, or a page that now states something false, blocks. How to write a page:
  [contributing/docs-style.md](contributing/docs-style.md).
- **Manual checks only where CI cannot reach** (the nested Groovy jar: the `trial-server` skill). Cover an escaped bug
  with a test or a rule, not another manual step.

## Build and test

```sh
./gradlew build                          # every node: compile (-Xlint:all, no warnings) and unit tests
./gradlew :1.21.1-neoforge:build         # one node (versions/<node>)
./gradlew runGameTestServer              # GameTest: headless server, this mod and the node's test mods (run/<node>/gametest)
./gradlew :1.21.1-neoforge:runServer     # trial dedicated server with the bridge (run/<node>/server)
uv run mcp/almighty.py call status       # one bridge call
```

One source in `src/`, one Stonecutter node per game version and loader in `versions/`; the committed source is written
for `1.21.1-neoforge`. Gradle runs on Java 25. CI checks a PR, draft or not,
with GameTests on two nodes (1.21.1 on NeoForge, the newest game on Fabric), compiling and unit tests on the others, a real client when
the client part changed, the GM host when it changed, and nothing of the mod when only files Gradle never reads did (most docs, tools,
`.claude/`: the `plan` job in `build.yml`); every node, client and system is checked at night, by a manual run of `build` (any
branch) and before a release. The required check is "Сборка и тесты". Python tools have their own unit tests (`python3 -m unittest discover -s <dir>/tests`); generated
files are checked with `python3 scripts/export_skills.py --check`, `gen_tools_md.py --check` and `store.py --check`. The
docs workflow (`docs.yml`) checks links and anchors (lychee, `lychee.toml`), Markdown lint (`.markdownlint-cli2.jsonc`)
and English/Russian twins (`python3 scripts/docs_check.py`).

## Hard invariants

- Parse parameters on the bridge thread; touch the world only on the server thread (`GmServer.onMain` or a job within
  the tick budget `work.ms_per_tick`). Mod code never loads a chunk synchronously (GameTests load their own); it reads through `getChunkNow`.
- Every transport calls `Dispatch.invoke`, the one choke point for the gate, deny list, pause, journal and audit. The
  caller comes from the request, never from parameters.
- Rights come only from the server's rights table; words never grant rights. Every policy refusal (403) says who can allow it.
- A hard ban closes a way, never a result: its refusal names the working way (or the server takes it, as `Reloads`
  and the restart wrapper do), and only a way an honest agent would use that stalls the tick past the watchdog, crashes
  the JVM, corrupts the save, leaves state that stops every start, or breaks who is who is banned; everything else is a
  right. A cap stands only at the measured failure or saturation
  point. The five rules: [vision.md](contributing/vision.md#principles), principle 2.
- Every call with effects opens a change; undo reverts what the GM's own operations recorded (builds, its commands'
  boxes, summons, given or taken items, settings, files, rules, memory), conflict-aware; the rest is `undoable: none`.
- Only `neoforge/`, `fabric/` and `compat/` import a loader or another mod.

## Where things live (`src/main/java/ua/zentix/almighty/`)

| Package | What | Detail |
|---|---|---|
| `Almighty`, `GmServer`, `Api`, `platform/`, `neoforge/`, `fabric/`, `work/`, `world/`, `building/`, `view/` | lifecycle, the loader seam, method table, jobs and the tick budget, chunk leases, building, views | [core](contributing/architecture/core.md) |
| `bridge/`, `mcp/`, `mcp/signin/` | HTTP bridge, lanes, agents and tokens, TLS, MCP endpoint and tools, OAuth sign-in; every method | [bridge-and-mcp](contributing/architecture/bridge-and-mcp.md) |
| `policy/`, `policy/rights/` | the gate, confirmations, presets, zones, roles, quotas, claims, the rights table | [policy-gate](contributing/architecture/policy-gate.md) |
| `policy/effect/`, `policy/ContentLimits`, `policy/DenyList` | effects read from vanilla's parse, content limits, deny list | [policy-effects](contributing/architecture/policy-effects.md) |
| `documents/`, `policy/ConfigFiles` | file areas, policy edits, the document store, export and import | [documents](contributing/architecture/documents.md) |
| `audit/`, `command/`, `mixin/` | audit, pause and stop, the change journal and undo, holds and the global lane | [journal](contributing/architecture/journal.md) |
| `scope/` | the ownership tree: what each call makes joins its scope; list, pause, stop (fence), undo | [scopes](contributing/architecture/scopes.md) |
| `act/`, `feed/`, `stream/` | commands, chat markup and buttons, the streams and `say` deliveries, `/gm`, status line, addressing, tickets | [feed-and-chat](contributing/architecture/feed-and-chat.md) |
| `mind/` | minds: registry, tokens, rights minus drop, lines and `for`, the host protocol | [minds](contributing/architecture/minds.md) |
| `knowledge/`, `policy/Profiles`, `policy/Setup` | base instruction, norms, roles, profiles, setup, notes and catalog | [knowledge](contributing/architecture/knowledge.md) |
| `client/program/`, `ui/` | the game master's programs on players' clients: the box, its parts, its host, the messages | [clients](contributing/architecture/clients.md) |
| `diagnose/`, `client/diagnose/` | what makes a client or the server slow, by mod | [clients](contributing/architecture/clients.md) |
| `packs/`, `act/Reloads`, `work/Restart` | reload, restart, GM datapacks, resource packs | [levers](contributing/architecture/levers.md) |
| `script/`, `rules/`, `query/`, `flow/` | Groovy scripts, event rules, conditions on data, programs of steps | [scripts-and-rules](contributing/architecture/scripts-and-rules.md) |
| `bot/`, `engine/`, `compat/`, `ui/`, `voice/`, `client/` | player bots, their path finding (vendored Baritone), mod compat, client part and voice | [bots-compat-voice](contributing/architecture/bots-compat-voice.md), [Bots and vision](contributing/agent-bots.md) |

Beside the mod: `plugin/almighty/` (GM skills, generated from the jar's notes), `mcp/gm/host/` (the GM host: one Claude Code
session per mind), `tools/live/` (the live measurement;
[harness](contributing/architecture/harness.md)); versions, CI and release gates:
[versions-and-loaders](contributing/architecture/versions-and-loaders.md); what each test covers:
[testing](contributing/architecture/testing.md).

## Where knowledge lives

- **This file**: what every session needs. Keep it short; add here only what applies everywhere.
- **`.claude/rules/<area>.md`**: pitfalls and must-knows of one area, scoped by `paths:` (Claude Code loads one when
  you touch its files; other agents read the one for the area they change).
- **`contributing/architecture/<area>.md`**: how each area works, in full. A new mechanism or fact goes into its page, never
  here.
- Before planning or changing bot or vision behavior (compat drivers and tests included), read
  [contributing/agent-bots.md](contributing/agent-bots.md) in full.
- **`.claude/skills/`**: procedures: `release`, `store-pages`, `trial-server`, `gametest`; `.claude/agents/reviewer.md`:
  the review round.
- Public docs: `docs/` (English) and `docs/ru/` (Russian, same paths; developer pages under `docs/develop/` are English
  only); the developer overview: [docs/develop/](docs/develop/README.md). Contributor and internal material:
  `contributing/`; store sources and the brand kit: `publish/`.
