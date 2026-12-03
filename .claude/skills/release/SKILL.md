---
name: release
description: Release a new Almighty version (bump, release notes, gates, GitHub release, open-skies-friends pickup). Use only when Artem has said in his own words to release this version.
disable-model-invocation: true
---

# Release Almighty

A release is public: do it only on Artem's own word for this version (not a relay). Store pages are a separate step,
the `store-pages` skill.

1. Bump `mod_version` in `gradle.properties` and the version in both `plugin/almighty` manifests
   (`plugin.json`, `.claude-plugin/plugin.json`); CI checks they match.
2. Write `docs/releases/<version>.md` (English; the GitHub release notes) and `<version>.ru.md` (Russian).
3. Run the character replay for the version and commit its radar `tools/replay/radar/v<version>.json`
   (`tools/replay/README.md`, "Radar and the release gate"); the radar gate runs
   `tools/replay/analyze.py --check … --compare v<last>` offline.
4. One real-model run is manual: put its row into `docs/releases/<version>.md`.
5. Merge into `main`, then run the `build` workflow on `main` with `release=true`
   (`gh api -X POST repos/zentixua/almighty/actions/workflows/build.yml/dispatches -f ref=main -f inputs[release]=true`).
   The workflow:
   - load test gate: stub 10/50/100 on a real 1.21.1 NeoForge server and 10/50 on the 26.1.2 Fabric node (100 reported,
     not gating until a 100-player run passes on the release host; `tools/loadtest/README.md` "Release"): nothing lost
     or silent, TPS held, no worse than the last release's `loadtest.json`, no message answered twice (a stub-10 run
     kills every 4th turn mid-request, G41);
   - radar gate (job "Радар", G42);
   - releases `v<version>` with every node's jar, the gate file and the load table in the notes.
6. open-skies-friends picks the jar up by itself (its `update` workflow, every 3 hours; run it manually to get it at
   once). Immersive Aircraft and Sable are pinned there: change them in an open-skies-friends PR together with the pins
   here.
