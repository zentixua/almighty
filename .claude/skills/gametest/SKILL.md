---
name: gametest
description: Run Almighty's GameTests on one node or all, read failures from the log, and add a new GameTest class or test structure.
---

# GameTest

Conventions for writing tests are in `.claude/rules/tests.md`; what each suite covers is in
`contributing/architecture/testing.md`.

## Run

- All nodes: `./gradlew runGameTestServer`; one node: `./gradlew :<node>:runGameTestServer` (nodes: `ls versions`).
- Each run writes `run/<node>/gametest/logs/latest.log` and exits with the number of failed tests. A failure is a
  `LogTestReporter` line there, a green run ends with `All N required tests passed`; Fabric writes `report.xml` as well.
- Unit tests: `./gradlew :<node>:test` (26.x NeoForge nodes run them under moddev's `unitTest`, Fabric nodes under Loom's `test`; Fabric unit tests bootstrap the
  game first through `fabric/GameBootstrap`).
- CI runs GameTest on two nodes for a PR (1.21.1-neoforge and the newest Fabric), and on every node at night, before a release and by a
  manual run of `build` on your branch; what else it runs when: `contributing/architecture/versions-and-loaders.md`.

## Add a test

1. Put it in an existing `Gm*GameTests` class of its area, or a new class in `src/devtest/java/ua/zentix/almighty/gametest/`.
2. Annotate a new class `@GameTestHolder(Almighty.ID)` as the others are (1.21.1 finds it so), and add it to the registrar's list (26.x: `gametest/v26/GmTestRegistry`, handed over by `v26/NeoForgeTests`
   or, on Fabric, `gametest/fabric/FabricTests` in the `almighty_gametest` test mod).
3. Version and loader differences of test setup go in `gametest/Gt` (rule event names, the break event, entity type
   constants). Tests of a mod without a build for a node sit in its compat constant (`//? if ia`).
4. Templates come from `scripts/gen_test_structures.py`: `floor` (16×16), or `field` (64×64) for a walk, a flight or a build
   that needs the room and costs a third of a second more.
5. Run the node you changed. A test that depends on the game version or the loader runs on each node it differs on, here or by a manual run of `build`.
