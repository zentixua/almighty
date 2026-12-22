# Stale issues: every open issue against current code

Checked on 2026-12-22 against `main` at `134c1599`. All 50 open issues were read with their comments. The review itself
closed nothing; the 12 below were closed on GitHub the same day at 13:56 UTC. Marks: (read) code, history or GitHub
was read; (assumed) not proven. Nothing was built and no test was run. `J/` = `src/main/java/ua/zentix/almighty/`, `R/` = `src/main/resources/`.

Result: **12 to close, 6 partly done (narrow them), 21 still valid, 10 in this update** (none is fixed yet) and one,
#741, postponed.

## Close

| Issue | Why | By what |
|---|---|---|
| #118 Commands on Brigadier parse trees | done | #143, #555, #603, #604 |
| #119 Forgery check on the component tree | done | #346, #555 |
| #120 Script guard on the Groovy AST | done | #342 |
| #131 First-run setup by conversation | done | #145 and later |
| #132 Own teleport without a button | done | rights by effect, tested |
| #134 Audit of the 29.11 friends game | obsolete | its sources and harness are gone |
| #165 Strike undo misses unloaded chunks | obsolete | #559 removed strike undo on purpose |
| #173 Flaky `undoRepliesInThePlayersLanguageAndOnce` | done | #281 |
| #183 Epic E1: leave legacy | done in this repository | #207-#209, #211, #212 closed |
| #618 Full Claude Code toolset in a box | done | #619, #620, #622-#624, #628, #629 |
| #637 Owner's own mind has no powers on `public` | done | #642 |
| #700 Eval `undo-platform` passes without the plugin | done | #703 |

Evidence, all (read):

- **#118.** One shared walk, `J/policy/CommandWalk.java`, feeds every reader the issue names: `DenyList.parsed`
  (`DenyList.java:229-234`), `CommandVolume` (sums `Effect.amounts().volume()`), `EffectReader`, and `Facts`, which
  describes commands from the parsed effects. `Confirmations.onlySelf` is gone. The two patterns left in
  `DenyList.java:102-103` read plain tokens (a number, a macro name), which AGENTS.md allows.
- **#119.** `J/policy/ComponentCheck.java` walks the canonical component after vanilla parsed it (clicks, `nbt`,
  `selector`, `translate`, hover, nested JSON). `Forgery.java` keeps only the letters check: the marker and, beyond
  the issue's wish, a game master's name written as a speaker. That remainder is deliberate (its class comment says
  why).
- **#120.** `J/script/ScriptGuard.java` is a `CompilationCustomizer` with a `ClassCodeVisitorSupport` visitor
  (line 182), installed in `Scripts.java:108`. Its comment gives the reason `SecureASTCustomizer` does not fit.
- **#131.** `J/policy/Setup.java:114` suggests a template from the world's facts; `GmServer.java:1354-1386` keeps
  setup open and hints the GM to ask once; `R/data/almighty/almighty/notes/setup.md` is the procedure. The owner's own
  templates are `config/almighty/profiles/<name>.toml`, tone comes from norms, `[style]` and the roles (`chaos.md`,
  `host.md`, …). `docs/features/server-setup.md` documents it all.
- **#132.** `teleport` and `spreadplayers` on oneself are `self.move` (`vanilla.json:117,127`), which a member
  holds in every template but `public` (there a builder does). `Decide.java:182-187` asks an
  owner only for what is unrestorable on others or the world. GameTest: `GmDecideGameTests.spreadplayersSelfAtOnce`
  (the exact case). `data get` is `read`
  (`vanilla.json:33`). The wider wish is in the pinned base, `gm/base.md:63` ("do what is asked at once and fully")
  and line 54.
- **#134.** It asks for an audit of one evening against `notes/game_master.md`, the supervisor prompt and the old
  runner. None of them exists: #303 replaced the note by `gm/base.md`, #613 replaced the runner by one session per
  mind. The causes named in #131 and #132 are fixed there; later games have their own issues (#677, #689-#697).
- **#165.** #559 (`43f56875`) deleted `StrikeShots`, the strike windows and the chunk listeners. `world.explosive` is
  `"undoable": "none"` (`vanilla.json:9`), and `docs/admin/audit-and-undo.md:19` tells owners so.
- **#173.** The fix the issue proposes is in: the test waits for the line too (`!said.isEmpty()`,
  `GmJournalGameTests.java:380-384`, since #281).
- **#183.** All children but #210 are closed as completed, and no `ADMIN_ONLY`, `SELF_ONLY`, `Effects.shadow` or
  `legacy` profile is left in the code (`[safety] ask_admin` stays on purpose, by effect kind). #210 (below) needs no
  epic.
- **#618.** `mcp/gm/host/src/mind.ts:142` gives the `claude_code` preset, `box.ts` and `box-run.ts` the box,
  `relay.ts` its only door; `web.read` is gone; `contributing/vision.md:111` has the new Limits. Its DONE comment
  leaves two small notes: the disk check walks synchronously, and boxes have no process limit of their own. File them
  only if they hurt.
- **#637.** `Gate.powers` (`J/policy/Gate.java:438`) used the agent's floor. Since #642 (`6b4be6db`, three hours after
  the issue) it uses `owned(…)` (line 606): the rights of the person the mind was opened for. A mind with no person
  still gets the floor, as intended. No test covers "`public` plus an owner's mind": `GmMindGameTests:493` checks only
  the guest.
- **#700.** The grader now needs Almighty's own call shape (`plugin/almighty/evals/undo-platform/graders/answer.md`).
  The commit message reports 3/3 with the plugin and 0/3 without; not re-run here.

## Partly done: narrow

- **#665** (does the pack pick up pre-releases?). Answered (read, `open-skies-friends` at `b4afbc2`): no. Almighty is
  `pin = true` in `pack/mods/almighty.pw.toml`; `update_pack.py releases` skips pinned mods, and `releases/latest`
  does not show pre-releases. The pack is on alpha.4, set by hand. **Left:** our two texts still say it "picks the jar
  up by itself": `contributing/architecture/versions-and-loaders.md:59` and `.claude/skills/release/SKILL.md:35`. Fix
  both, close.
- **#210** (Open Skies to `friends` + `survival-friends`). The repository part is done (#296), and its steps no longer
  exist (no `legacy` profile, no `/almighty migrate`). The pack's README says the server was reinstalled clean with
  default settings. **Left:** one look at the live server. Without a whitelist or with over 30 slots, a fresh world
  starts on `public` (`Setup.java:116`), not `survival-friends`. If it is on the wanted profile, close.
- **#705** (dead links). All 25 "errors" are false: 22 are the bridge's own `127.0.0.1:25650`, 3 are CurseForge
  answering 403 to robots. `lychee.toml` excludes neither, so the job comments again every Monday. **Left:** exclude
  loopback and accept CurseForge's 403, then close.
- **#121** (translations for every language). The text comes from the lang files now, but
  `GmMessages.java:15,51-57,66-72` and `Summary.java:40` still know only `ru_` and English. **Left:** load every lang
  file, pick by locale; plural forms per language are the real cost.
- **#122** (split the largest classes). Eight split PRs landed (#582-#584, #589, #595, #597, #608, #610), yet
  `GmServer` is 1751 lines (1111 when filed), `Bots` 951, `Rules` 973. The names and numbers are old. **Suggest:**
  restate it for `GmServer` alone, or close it, since AGENTS.md already carries the general rule.
- **#136** (public-server toolkit). In place: limits per role by effect (`profiles/public.toml`, `rights/Usage`),
  questions to staff (`OwnerAsks`), `/almighty undo since <time> [agent]`. Missing: rollback by player, teleport
  warm-ups, kits, an abuse score. The last three are per-scenario features that principle 1 argues against.
  **Suggest:** narrow to "undo since, for one requester"; what players themselves did belongs to #744.

## In this update

#741 (speech) was postponed by Artem the same day and stays open.

Issues #575, #577, #689, #690, #693, #739, #740, #742, #744, #745: in this update. None is already fixed (read):
`Fingerprints.held` covers items only (#575, `Undo.java:642`); `Bots.mine` compares only the spawning agent (#577,
`Bots.java:461`); an offline requester is a 409 (#693, `EffectDecisions.java:402`); `WalkTo` has no y and stops as
`stuck` (#689, #740, `Steps.java:523`); no creative-slot packet exists (#690).

## Still valid

| Issue | What still holds (read) |
|---|---|
| #743 | Load gate tail; no change to it since it was filed. Dropped from this update, cause unknown |
| #734 | The test fails if two real clock readings are 1 ms or more apart (`Ticks.java:65`), so any pause trips it. #729 did not touch it |
| #720 | Its own grep still finds the labels in all the listed pages; #721 cleaned only the rules and AGENTS.md |
| #717 | The test still cleans up only on a failed check, not on a timeout (`GmScopeGameTests.java:201-224`) |
| #709 | A standing reminder; `effort` is still `low` (`mcp/gm/host/src/config.ts:69`) |
| #697 | `TELL_HELD_MS = 2 * 60_000` is hard-coded (`J/feed/Status.java:49`) |
| #696 | `[workspace] domains = []` still means any public host. Waits for a decision |
| #694 | All four: `CommandRunner:112`, no `groovy-json` in the jar, one symbol per kind in `BlockText`, `Dispatch:389` |
| #692 | `Host.report` adds spend to the mind's root and opening scope only (`J/mind/Host.java:467-468`) |
| #691 | Only `build` and undo get a bar (`Status.java:337`). Dropped from this update, which is no reason to close |
| #684 | `docs/images/` holds only the three rendered views, no client screenshots |
| #679 | `Chat.whisper(text, lang)` uses the main name; `send` has `speaker` but does not pass it (`Deliveries.java:447`) |
| #677 | `gm/base.md:18` is unchanged. The fix is ready and measured in PR #680, not merged |
| #663 | The default is still 60 s (`VoiceConfig.java:34`). Waits for ElevenLabs; their pages were not re-read here |
| #611 | Nodes apart from the registry, no shared hourly window, two readings of "moves" (`EffectDecisions:999`, `EffectReader:443`) |
| #609 | `CommandWalk.java:296` caps forks, not searches; `summon` and `positioned over` are still not applied (line 258) |
| #576 | `scoreboard` is `world.rules` for every target, undo `partial` (`vanilla.json:105`) |
| #572 | `Holds` are keyed by a box, the global lane by a setting; neither covers one player's inventory |
| #563 | `place` is still `partial` with no `box` (`vanilla.json:91`) |
| #277 | Parked by Artem until live games show a need; no owned zones in the code. Could be closed as decided |
| #123 | Endpoint and OAuth server are still hand-written; no record of the re-check was found |

## Side note: open pull requests

Finished or abandoned; closing them loses nothing on `main` (read):

- **#38, #39, #59, #75, #93**: tracking PRs of the November missions. Each ends with a DONE comment and adds only
  report files; the work landed in other PRs.
- **#669**: an empty receipt. Its own DONE comment says it can be closed.
- **#671**: a draft of the user guide, superseded by the docs steps #672-#683 (assumed from the same scope;
  the two texts were not compared). It conflicts with `main` in many files.
- **#116**: one more AGENTS.md rule, untouched since 29.11 and conflicting. Merge the sentence afresh or close.

Not abandoned: **#680** (done and reviewed; conflicts only in the two `unreleased.md` files; closes #677).
Dependabot's #711, #737 and #738 are current; #711 would move the Node types to 26 while the host promises Node 22.12
(`package.json`), so it is better declined.