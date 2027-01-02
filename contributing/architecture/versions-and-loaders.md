# Versions, loaders, CI and release

The Stonecutter build, per-node differences, the GameTest wiring per loader, CI and the release gates (the step-by-step release is the `release` skill).

```sh
./gradlew build                          # every node: compile (-Xlint:all, no warnings) and run unit tests
./gradlew :1.21.1-neoforge:build         # one node (versions/<node>)
./gradlew runGameTestServer              # GameTest: headless server, this mod and the node's test mods (run/<node>/gametest)
./gradlew :1.21.1-neoforge:runServer     # trial dedicated server with the bridge (run/<node>/server)
uv run mcp/almighty.py call status       # one bridge call (address and token at the top of the script)
```

Versions and loaders (Stonecutter 0.10, `settings.gradle`, `stonecutter.gradle`): one source in `src/`, one node per
game version and loader in `versions/<version>-<loader>/gradle.properties` (Minecraft, loader, Java, Groovy and
compat versions), built by `build.<loader>.gradle`. Code that differs by version sits in Stonecutter conditions
(`//? if >=26.1 {` … `//?} else {` … `//?}`); the loader is a constant (`//? if neoforge`). The committed source is
written for `vcsVersion` (`1.21.1-neoforge`); switch the active node with Stonecutter's `Set active project to …`
tasks and switch back to `vcsVersion` before committing (`"Reset active project"`). Gradle runs on Java 25 (Stonecutter
0.10 needs it, Gradle 9.9); nodes compile with their own toolchain. Jars: `almighty-<mod_version>+<version>-<loader>.jar`.

Game-version differences live in `platform/Mc` (vanilla across versions: profiles, permission sets, heights,
spawn, NBT, chunk positions, text events, interaction results, registries), in plain renames in `stonecutter.gradle`
(`ResourceLocation`→`Identifier` …; only renames whose new name never appears in the 1.21.1 source, as a replacement
also runs in reverse) and in a few local conditions (tickets in `world/Areas`, bot packets, `BuildJob` placement).
Commands go through `platform/CommandTree`: registering ours, reading a parse, running one. From 26.4 vanilla turns the
registered tree into two of its own that parse with permissions only, never with who typed the command, so a requirement
of ours that asks who (`CommandTree.asks`: owner, console, first owner) is checked when the command runs, against its
source, for every such node on the path, and refused inside a function (`GmOwnerCommandGameTests`). A bare
`requires(s -> …)` of ours stops the start there. `CommandTree.of` is the vanilla tree read back with a source, for the
policy code that walks a parse: it asks only the level, exactly as the parse that runs, because vanilla runs a line's
`execute` part before our refusal (`mayUse` asks who as well). A few argument values changed class without a compile error (`Mc.dimensionId`,
`Mc.mobEffects`, `Mc.inlineValue`): the policy code reads them only through these.
Compat modules exist per node: `compat_<mod>` in the node's properties sets the constant (`//? if ia`) and Stonecutter
leaves `compat/<mod>/` out where the mod has no build. GameTests: on 26.x the same test classes are registered by
`gametest/v26/GmTestRegistry` (Stonecutter points the 1.21.1 annotation imports at look-alikes there; one
`TEST_FUNCTION` and one `FunctionGameTestInstance` per method, one empty environment per batch, the origin moved one
block down so `absolutePos` means what it means on 1.21.1); the loader hands them over: `v26/NeoForgeTests`
(registry events) or, on Fabric, the test mod `almighty_gametest` (`src/fabric/devtest/fabric.mod.json`, devtest
source set; `gametest/fabric/FabricTests` registers functions at init and batches and instances where Fabric API
registers its own, `FabricGameTestMixin`). Version and loader differences of test setup are in `gametest/Gt`: rule
event names (Fabric: Fabric API callbacks), the break event, entity type constants (26.3: `EntityTypes`). Fabric
has no cancellable entity-join callback, so the script test's guard cancels a zombie's damage there
(`ServerLivingEntityEvents.ALLOW_DAMAGE`) instead of its arrival; a server-wide cancel without a place is a game
message there (chat carries its player). Tests of a mod without a build for the node sit in its compat constant
(`//? if ia`). New test classes go into the registrar's list. Fabric unit tests bootstrap the game first
(`fabric/GameBootstrap`, a JUnit launcher listener registered from `src/fabric/test`). Fabric's GameTest run
(`runGameTestServer` → Loom's `runGametest`) writes `run/<node>/gametest/logs/latest.log` and `report.xml` and exits
with the number of failed tests, as NeoForge's.

CI (GitHub Actions, `build.yml`) has a short build and a full one. The **short** one checks every PR, draft or not, and every push to
`main`: first the plan with the toolkit's quick checks, then side by side the GM host's build and tests on Linux, two nodes with
unit tests and GameTests (the oldest NeoForge and the newest Fabric), and the job "Other nodes", which compiles the other five
with their GameTests and runs their unit tests, but the slow ones tagged `same-everywhere`. The plan leaves out what the change cannot touch: the nodes, when it changes only files the Gradle
build never reads (the pattern in `plan` is the list: docs but not the reference pages, `mcp/`, `plugin/`, `tools/`, `scripts/`,
`.claude/`, top-level `*.md` but not `NOTICE.md`, issue and PR templates, `.github/scripts/`, the publish workflow; renames count
both paths); the host, when it changes nothing the host reads (`mcp/`, `plugin/`, the licence, `gradle.properties`,
the workflow); the real clients of the two nodes (`scripts/check_dev_runs.sh`), unless it changes the client part, its web engine, their tests,
a mixin or a Gradle file. The required check is "Сборка и тесты", which waits for all of them.
The **full** one checks every node with GameTests and real clients, and the GM host packed, installed and on Windows and macOS: every night
(a red night opens the issue "The nightly build failed"), for a release, and by a manual run of `build` on any
branch: run it by hand before merging a change that a game version or a loader answers differently (platform code, mixins, a new node).
Only it leaves artifacts, `almighty-<node>` with each node's jar. What a PR therefore does not see: a GameTest that fails on another node alone,
a client broken by a change outside the client part, a host fault on Windows or macOS alone, a broken package of the host.
The account's runners are few and shared with its other repositories, so a job that others wait for costs a wait of its own.
Gradle's caches (one for each of the two nodes, one for the others together) and the game's assets per game version are written by a
push to `main` that finds none for its Gradle files, and read by PRs; a full build writes them too, all but the one for the others together.
All must fit GitHub's 10 GB per repository, or they evict each other. Release: bump `mod_version` (`gradle.properties`) and both `plugin/almighty` manifests (CI checks), write `docs/releases/<version>.md`, merge
into `main` and manually run `build` on `main` with `release=true`; after the checks the load gate runs (job
"Нагрузочный тест": the release's NeoForge 1.21.1 jar on a real server, the GM host with stub minds, 10/50/100 bot
players and 10 with the host killed; `tools/live/README.md`, "Release load gate"; 100 reports without gating), then the
workflow releases `v<version>` (a GitHub pre-release when the version has a SemVer pre-release part, `1.0.0-alpha.1`) with every node's jar, the GM host `almighty-gm-host-<version>.tgz` (an npm package, `mcp/gm/host/pack.mjs`; the full build's "GM host" job packs it and runs it installed, and the "GM host on Windows" and "GM host on macOS" jobs run the same file; the required check does not wait for macOS), the install command's archives `almighty-host-<version>-<system>.tar.gz` with `SHA256SUMS` over them and the jars (`archives.mjs`; the "Install command" jobs and the macOS ones run the command from them), the gate file `loadtest.json` (the next release's baseline) and
the notes followed by the gate's table; the release run builds those jars with `docs_ref=v<version>`, so their
links into the docs (`Docs`) open the tag, while every other build links `main`. Last, the job "Install command's address" puts that release's `install.sh` and
`install.ps1` on GitHub Pages (`https://zentixua.github.io/almighty/`; the repository's Pages source is "GitHub Actions"). Versions go `1.0.0-alpha.N` (GitHub only), `1.0.0-beta.N` (stores, Beta type),
`1.0.0` (Release type). The live measurement with real models (`tools/live`: CRITERIA §2b
checks 1-6 against the real host and a trial server) is a manual step before it, whose numbers go into
`docs/releases/<version>.md`.
open-skies-friends picks the jar up by itself (its `update` workflow, every 3 hours; run it manually to get it at once).
On 1.21.1 `neo_version` (what we build and test on; Neo-Ledger needs 21.1.265) is newer than `neo_version_min`, the oldest
an owner may run: the jar's metadata and the docs tables carry the minimum, and the release load gate runs on it. Neo-Ledger comes from CurseMaven by file id
(`compat_ledger`), the one repository whose files are checked by checksum: a new id needs its line in
`gradle/verification-metadata.xml` and in `docs/features/compatibility.md` with its Russian twin.
Immersive Aircraft and Sable are pinned there: change them in an open-skies-friends PR together with the pins here.
Modrinth and CurseForge pages use the manually triggered `publish` workflow: `draft` (hidden Modrinth draft),
`submit`, `release`; one file per release jar (the `plan` job: Java and optional mods from the node's
`gradle.properties`); fields: `publish/store/modrinth.json`;
procedure: `publish/store/listing.md`. Store pages are assembled from `publish/store/description.md` and `description.ru.md`
(English, then Russian) by `scripts/store.py`; CI `--check` also checks the summary, categories and every store image.
