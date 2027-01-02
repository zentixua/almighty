---
name: release
description: Release a new Almighty version (bump, release notes, live measurement, GitHub release, open-skies-friends pickup). Use only when Artem has said in his own words to release this version.
disable-model-invocation: true
---

# Release Almighty

A release is public: do it only on Artem's own word for this version (not a relay). Store pages are a separate step,
the `store-pages` skill.

Versions are SemVer pre-releases on the way to 1.0.0 (Artem, 07.12.2026): `1.0.0-alpha.N` (GitHub pre-release only,
for friends and test servers), then `1.0.0-beta.N` (also on Modrinth and CurseForge, Beta type: the first public
store page), then `1.0.0` (Release type, together with the trailer). The build workflow marks a version with `-` as a
GitHub pre-release; the publish workflow takes the store type from it (`-alpha` alpha, other `-` beta, none release).

1. Bump `mod_version` in `gradle.properties` and the version in both `plugin/almighty` manifests
   (`plugin.json`, `.claude-plugin/plugin.json`); CI checks they match. Then run `python3 scripts/store.py`: the store
   pages and `wiki_url` move their links to the new tag.
2. Turn `docs/releases/unreleased.md` into `docs/releases/<version>.md` and its Russian twin into
   `docs/ru/releases/<version>.md` (`git mv`): title `# Almighty <version>`, the date line of
   `contributing/docs-templates/release-notes.md`, two to five sentences on top, empty headings removed. Start a fresh
   `unreleased.md` pair from the template. The English file is the GitHub release notes and the store changelogs.
   Update the supported versions in `SECURITY.md`, and check that screenshots the notes name are current.
3. Beta and release only (an alpha skips it): run the live measurement on the release's 1.21.1 jar (`tools/live/README.md`: the smoke first, then checks 1-6 as
   the release needs; it costs money, so say what it cost) and put its numbers into `docs/releases/<version>.md`.
4. Merge into `main`, then run the `build` workflow on `main` with `release=true`
   (`gh api -X POST repos/zentixua/almighty/actions/workflows/build.yml/dispatches -f ref=main -f inputs[release]=true`).
   Once the checks and the load gate pass (job "Нагрузочный тест": stub minds, 10/50/100 bot players and 10 with the
   host killed, against the last release's `loadtest.json`; `tools/live/README.md`, "Release load gate"), the
   workflow releases `v<version>` with every node's jar, the GM host `almighty-gm-host-<version>.tgz`, the install command's archives with `SHA256SUMS`, `loadtest.json` and the notes followed by the gate's table.
   Those jars are built with `docs_ref=v<version>`, so their links (`ua.zentix.almighty.Docs`) open the docs at the
   tag; a jar built any other way links `main`.
   The last job publishes that release's `install.sh` and `install.ps1` on GitHub Pages: from then on the install command gives this version.
   A failed gate: read the `loadtest-runs` artifact, fix, and run the release again.
5. open-skies-friends picks the jar up by itself (its `update` workflow, every 3 hours; run it manually to get it at
   once). Immersive Aircraft and Sable are pinned there: change them in an open-skies-friends PR together with the pins
   here.
