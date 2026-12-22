# Critic's findings

One fresh critic, 2026-12-22, who designed none of this. Marks: (run) done by the critic here, (read) in the named
source, (assumed) neither. Order: gm-host.md, STALE-ISSUES.md, bots.md, history.md.
Not reviewed: bugs.md, items.md and mc-26.4.1.md (built in their own tasks, each with its own review round) and voice.md
(postponed). Each "Result" line was filled by the lead of this task.

## gm-host.md

Holds up: one npm package, no image, no executable, no installer, no Java pairing. The two path faults are real and PR
#750 fixes them. The packed file installs and starts under npm 10.9.9 and npm 12.2.3 with install scripts off (run).

### Answers to the lead's questions

| Question | Answer |
|---|---|
| Does npm 12 refuse remote tarball URLs? | Yes. `allow-remote` defaults to `none` ([config][cfg], [12.0.0][cl]) (read); `npx -p http://…/x.tgz` ended with `EALLOWREMOTE` (run) |
| Does npm 12 skip dependencies' install scripts? | Yes, unless the root's `allowScripts` allows them ([12.0.0][cl]) (read) |
| Do we need them? | No: no package in the installed tree has one (run: no `hasInstallScript` in the lock file) |
| Can trusted publishing do the first publish? | No: "The package you're configuring must already exist on the npm registry" ([npm trust][tr]) (read) |
| From the GitHub release alone? | Yes, but download first; the URL itself fails on npm 12 (run) |

The command without npm publishing, in the server's folder, after downloading the file there (run with the spike
package and `--help`, npm 12):

```sh
npx -y -p ./almighty-gm-host-<version>.tgz almighty-gm-host
```

[cfg]: https://docs.npmjs.com/cli/v12/using-npm/config
[cl]: https://github.com/npm/cli/blob/latest/CHANGELOG.md
[tr]: https://docs.npmjs.com/cli/v12/commands/npm-trust

### H1 (serious): `service` cannot work as written, and conflicts with the decision

- Claim: `almighty-gm-host service` prints today's unit "with this machine's paths filled in"; "the service installs
  into its own folder and keeps today's daily SDK update".
- Evidence (read): the first run saves to the owner's home (`~/.almighty-gm-host` in the spike). Today's unit has
  `DynamicUser=yes` and `ProtectHome=yes`, so it cannot read it. It reads `/etc/almighty/host.toml` and `host.env`,
  which the lead decided to keep. Nothing says who copies the settings, what "its own folder" is or what installs
  there.
- Change: delete the `service` command. The package already carries the units (PR #750). Keep the unit names,
  `/etc/almighty` and the state folder; only the program's path changes. Fixed layout:
  - host folder `/srv/almighty`, filled by `npm install --omit=dev ./almighty-gm-host-<version>.tgz`;
  - host unit: `WorkingDirectory=/srv/almighty`, `ExecStart=/usr/bin/node
    /srv/almighty/node_modules/almighty-gm-host/dist/src/main.js --config /etc/almighty/host.toml`;
  - update unit: `WorkingDirectory=` and `ReadWritePaths=/srv/almighty`; its command stays. In this layout it moved
    the SDK from 0.3.352 to 0.3.355, and a second run left `package-lock.json` unchanged, on npm 10 and 12 (run). It
    still ran with the `.tgz` deleted (run, with nothing newer to fetch).
- Not run: systemd itself, boxes under the unit in this layout. One manual start before release.
- Result: accepted; `service` deleted, the layout is in "Chosen way" 5.

### H2 (serious): existing alpha.4 installs break, and nothing says so

- Evidence (read): their units point at `/srv/almighty/mcp/gm/host`. The new package has no such folder, so the steps
  in `docs/install/updating.md` (unpack `.tar.gz`, `npm ci`) no longer apply.
- Change: no migration code. "Update the GM host" in `updating.md` (both languages) gets this section:
  1. `systemctl stop almighty-gm-host almighty-gm-host-update.timer`.
  2. If your `host.toml` is still in `/srv/almighty/mcp/gm/host`, move it to `/etc/almighty/`. Remove a `plugin_dir`
     line that points at `/srv/almighty/plugin`: the plugin is inside the package now.
  3. Delete `/srv/almighty/mcp` and `/srv/almighty/plugin` (a git clone: use a new empty folder instead).
  4. `cd /srv/almighty && npm install --omit=dev ./almighty-gm-host-<version>.tgz`.
  5. Copy the units from `node_modules/almighty-gm-host/` to `/etc/systemd/system/` and put your own values back
     (token path, `InaccessiblePaths`, `CPUAffinity`, memory). `systemctl daemon-reload`, start both.
  6. `/etc/almighty/host.env` and `/var/lib/almighty-gm-host` stay: every mind resumes. Later updates are steps 1, 4
     and start.
- Result: accepted; the section is in gm-host.md.

### H3 (serious): a second server silently gets the first server's host

- Claim: "Later runs ask nothing."
- Evidence (read): the settings are one file per user, and `setup.mjs` looks for the server only when that file is
  missing. Run in server B's folder, the command starts a second host for server A, on the same state folder.
- Failure: B gets no game master; two hosts work on A's minds.
- Change: if the current folder (or `--server`) holds a token other than the saved `token_file`, stop and say: these
  settings are for A; for B give `--config <file>` with its own `state_dir`. One comparison and a test.
- Result: accepted; the check and its test are in "Chosen way" 2 and Tests.

### H4 (serious): the first publish needs a person, and two details stop it

- Evidence: trusted publishing needs an existing package (above). `npm stage publish` can create a new package, but
  needs a login and an approval with two-factor sign-in ([npm
  stage](https://docs.npmjs.com/cli/v12/commands/npm-stage)) (read). npm 12 refuses to publish a pre-release such as
  `1.0.0-alpha.5` without `--tag` (run). The packed `package.json` keeps `"private": true` (read, `pack.mjs` in PR
  #750), which npm refuses to publish.
- Change: write the order down. (1) Artem signs in and publishes the release's own `.tgz` by hand: `npm publish <file>
  --tag latest`. (2) Set the trusted publisher; it expires unless a publish succeeds within 2 days
  ([read](https://docs.npmjs.com/trusted-publishers)), so do it with the next release at hand. (3) CI publishes from
  then on, also with `--tag`. Drop `private` from the packed copy only when Artem agrees to publish.
- Until then `/almighty minds` must not print `npx almighty-gm-host@<version>`: it would be a 404 (run today). Print
  the release's command, or the docs link.
- Result: accepted; publishing order in "Size, risks, order", no npx line before the publish.

### H5 (serious): the subscription question is wider than the relay

- Claim: setup asks "for an API key, never for a subscription token"; the grey area is only the relay's
  `CLAUDE_CODE_OAUTH_TOKEN`.
- Evidence (read): in the same setup, Enter means "this user's own Claude Code sign-in", which is usually a
  subscription. The [legal page](https://code.claude.com/docs/en/legal-and-compliance) says developers using the Agent
  SDK "should use API key authentication", may not "route requests through Free, Pro, Max, or Ultra plan credentials
  on behalf of their users", and that plan limits assume "ordinary, individual usage". A host answering other players
  on the owner's plan is close to that, box or no box. This is the critic's reading, not legal advice.
- Change: setup asks for the API key and does not offer Enter as an equal choice. Without a key it says what Claude
  Code itself found (`authMode`) and links the page. Artem's question 2 covers both routes.
- Result: accepted; setup asks for the key, question 2 covers both routes.

### H6 (minor): the token and npx

- Reading the token by path is as safe as today: the same process, nothing copied, and boxes are denied the server's
  folder (`mcp/gm/host/src/box.ts`). The token is not printed.
- What does change: `npm ci` checked a lock file; `npx` and `npm install <tgz>` do not. `@<version>` pins only our
  package; about 110 others float within their ranges (run: 112 added). All of them run as the user who can read the
  `gm` token. npm 12 no longer reads a shipped `npm-shrinkwrap.json` (read).
- Change: say so in one line of the design. `sandbox-runtime` and `smol-toml` are pinned already; the SDK floats on
  purpose. No further machinery.
- Result: accepted; named under Risks.

### H7 (minor): macOS and Windows are promised before they are proven

- The design says honestly that neither was run, yet the table says "yes". PR #750 adds a Windows job. Nothing covers
  macOS: add `macos-latest` to that job, or write "not tested" in the docs. The `schtasks` and LaunchAgent lines were
  not run either: test each once or leave them out.
- Result: accepted; macOS job added, both autostart lines wait for a real try.

### H8 (minor): small gaps for the builder

- Name the settings folder: only the spike shows `~/.almighty-gm-host`. State lives elsewhere
  (`~/.local/state/almighty-gm-host`), so "Uninstall: delete the settings folder" leaves it. Name both.
- A Linux owner who runs as root gets no boxes: setup should say it before asking for a key.
- PR #750 changes the release asset but not `docs/install/`, so between it and PR 2 the docs on `main` describe a
  `.tar.gz` that no longer exists. Merge both before any release.
- #637 is closed as fixed; the GameTest this file asks for ("`public` plus an owner's mind") still does not exist. Put
  it in PR 2 or in the bugs task.
- Result: accepted; both folders, root and the merge order are named, the #637 test is in PR 2.

**Verdict: PASS AFTER CHANGES: H1, H2, H3, H4, H5.** H1 makes the design smaller. PR 1 (#750) is not blocked: all five
belong to PR 2 and to publishing.

## STALE-ISSUES.md

All 12 "close" verdicts were checked against the code or history, and none is wrong: #118 (`DenyList.parsed`,
`CommandVolume`), #119 (`ComponentCheck`, `show_dialog` included), #120 (`ScriptGuard`), #131 (`Setup.suggest`), #132
(`vanilla.json`, `spreadplayersSelfAtOnce`), #134, #165 (`43f56875`), #173 (`!said.isEmpty()`), #183 (children closed,
no legacy names left), #618 (`mind.ts:142`), #637 (`Gate.powers` uses `owned`), #700 (grader). #134 rests on the
issue's text and this file's account; the rest is (read). The counts add up: 12 + 6 + 21 + 11 = 50.

### S1 (minor): out of date

- All 12 were closed on GitHub at 13:56 UTC (read), so "Nothing was closed" is no longer true. #741 (voice) is
  postponed by Artem, so it leaves "In this update".
- Change: update both lines.
- Result: both lines updated.

### S2 (minor): #637 was closed without a test

- The file says itself that no test covers it. See H8.
- Result: the test goes into GM host PR 2.

### S3 (minor): wrong line

- `ScriptGuard`'s visitor starts at line 182, not 235.
- Result: corrected.

**Verdict: PASS.** The other sections (partly done, still valid, pull requests) were not re-checked beyond the counts.

## bots.md

Checked by re-running, not only by reading. The spike was copied to a separate folder and got ten GameTests of the
critic's own on 1.21.1-neoforge, `All 10 required tests passed` (run). The tests and the three changed spike files are
in [spikes/bots/critic](spikes/bots/critic) for the build thread. "Shown to work" below means it ran there.

Confirmed:

- **Cost.** `bots-sum.py` over the raw log gives the file's table exactly. The 67 ms tick is explained: it lies in the
  window 14:36:18-14:36:23, and `gc.log` has a 52.2 ms collector pause at 145.3 s, which is 14:36:22. The engine did
  not use that time (CPU 3.3 ms at most). Write that in place of "cause unknown".
- **No synchronous load.** The detector is sound: a load waited for inside `getChunk` runs its event on that same
  stack.
- **The worker touches no live world.** It reads the copy, the world border as numbers, and per-state data. Shapes are
  asked with a null world inside a `try`, `isPathfindable` takes only the state, block entities answer null (read).
- **Doors** go through `Controls.use` and the loader's event, so claims decide. A refusal answers `FAIL`, so the held
  item is not used instead (read, `AlmightyNeoForge.java:113-118`).
- **26.4.1 (#747).** The 26.3 tree gives 5 compile errors in one file, `MovementHelper.java`: flowing fluids are no
  longer separate, and `meltsInto()` is an instance method. Five changed lines and `:26.4.1-fabric:compileJava`
  succeeds (run). So the vendored code survives the port; its GameTests there were not run.
- **Licence.** LGPL-3.0-or-later source may be shipped inside a GPL-3.0-only work; the four duties listed are right
  (read).

### B1 (serious): after a scope pause the bot stands still

- Claim: "Cancelling uses today's `Step.cancel`"; pause is not mentioned.
- Evidence (run): `scope.pause` for 40 ticks, then `scope.resume`: 40 ticks later the bot had not moved at all; it
  went on only within the next 90. `Bot.runPrograms` releases all keys on a pause, but `PathWalk.pressed` still lists
  them as held, so they are never pressed again until the engine's 100-tick movement timeout loses the path.
- Change: compare with `bot.controls.held()`, as today's `WalkTo.press` does, not with a private set alone. GameTest:
  pause, resume, moving again within 10 ticks.
- Result: accepted; rule 2 in bots.md.

### B2 (serious): under water below a roof the bot drowns without searching

- Claim: "surfaces first when under water".
- Evidence (run): in a flooded room with a roof the driver held jump for all 1200 ticks: 0 searches, health falling,
  and the answer was only `did not arrive within 1200 ticks`. In an open tank 16 deep, started at the bottom, the rule
  is right: arrived in 142 ticks at full health.
- Change: if the bot has not risen for 40 ticks, end with a reason such as `under water with no way up`. Shown to work
  (answer after 64 ticks). The engine itself has no paths under water, so do not promise more.
- GameTests: the open tank (arrives, health not lower) and the flooded room (that reason, within 100 ticks).
- Result: accepted; rule 3 in bots.md.

### B3 (serious): a nether portal counts as free ground

- Evidence (run): a creative bot with a portal in the straight line walked in, came out in the Nether and ended with
  `no way found`. In survival it crossed one in 5 ticks and stayed, by luck of the delay. Lava, fire and magma were
  avoided.
- Change: add `NETHER_PORTAL` to the blocks the engine never enters (one line in `BaritoneAPI`'s settings,
  `blocksToAvoid`; `END_PORTAL` is excluded already, check `END_GATEWAY`). End the step with a reason if the bot's
  dimension changes under way.
- Result: accepted; rule 4 in bots.md.

### B4 (serious): a refused door is clicked again and again, and the agent is not told

- Claim: "`Bots.refusal` decides them".
- Evidence (run): with the click refused, the bot clicked the door 156 times in 691 ticks and answered `lost the path
  6 times`. Each click is one more `refused` line in the bot's inbox (read). The answer names neither door nor claim.
- Change: when a use the engine asked for did not open the door, stop after the first refusal with its reason and the
  door's position. Do not search round it in this update. GameTest with a real claim or zone and an agent's bot: at
  most 2 clicks, and the reason in the result.
- Say also in the docs that only doors a hand can open count, and that doors stay open behind the bot (it closes
  none).
- Result: accepted; rule 5 in bots.md.

### B5 (serious): the form that ships was never built, and the file does not say which form is committed

- Claim: "plain source under `src/main/java`, renames by Stonecutter `replacements`" and "one identical source on
  all".
- Evidence: the spike compiled five separately generated trees from `versions/<node>/engine` (`worktree.patch`,
  `nodes.py`). In this repository committed source is written for 1.21.1, so the 26.3 tree cannot be committed as it
  is. Replacements apply to all of `src/`. `getMinBuildHeight` -> `getMinY` breaks the rule in `stonecutter.gradle`
  that a new name is absent from the source (`platform/Mc.java:296` has it). The tool-tag list and
  `setSelectedSlot(...)` are not plain renames either. The other names do not occur in our code (run, grep).
- Change: state that `sync.py` writes the 1.21.1 form, with `//?` conditions where a rename is not plain and `Mc` for
  the height. Put the files under `src/main` first, and build and test all nodes before writing the rest. Commit
  `sync.py` outside `contributing/design/`, with the upstream commit pinned in it.
- Plan for 26.4.1 as a sixth node: the fluid and `meltsInto` lines need conditions.
- `sync.py`'s check is weaker than described: a file that contains "bsi" anywhere is exempt from it. No raw block read
  is left today (run, grep), so let the proposed unit test guard this, without an exemption.
- Result: accepted; rule 1 and 10 in bots.md.

### B6 (serious): modded blocks lower than a full cube count as empty space

- Claim: "odd shapes may be seen as impassable or free (assumed)".
- Evidence (read): what the engine does not know by class is passable when `isPathfindable(LAND)`, and vanilla's
  default for that is "not a full cube". A modded table, chair or machine that does not override it is free space to
  the search. The bot pushes against it, loses the path and gets the same path again, up to 6 times. A scan of all
  vanilla states (run) found doors, gates, ladders, scaffolding and blocks up to 0.5 high, so vanilla is fine; a
  modpack server is not.
- Change: in `canWalkThroughBlockState`, before the last `isPathfindable`, answer NO when
  `state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)` is higher than 0.6, except ladder and
  scaffolding. Catch exceptions there as `isBlockNormalCube` does. It is computed once per state. The scan as a
  GameTest keeps it.
- Result: accepted; rule 6 in bots.md.

### B7 (minor): warm-up and copy, answer to the build thread

- Class loading can move off the server thread. The engine's static fields hold only settings, constants, blocks and
  two or three `ItemStack`s (read). On 26.x item stacks need bound components, so start it when the server has
  started, not at mod load. Do it on the path worker, once, at the first bot's spawn: `Class.forName` over the
  engine's top-level classes, then `canWalkOnBlockState` over `Block.BLOCK_STATE_REGISTRY`. That took 168 ms
  off-thread (run).
- The copy can be split simply: a loop index over the 121 columns, 24 a tick, search when done. The bot stands
  meanwhile, 5 ticks more per search. A copy that spans ticks is safe, because the executor checks the next steps
  against the live world (`costVerificationLookahead` 5) and searches again. Compute the start block after the last
  part, not before.
- Measured on a flat world, first search in the JVM: 35.8 ms in one piece; with both, the worst part 0.37 ms (run).
  Build both; together about 40 lines.
- Not removed by it: the first ticks of a bot still cost up to 30 ms CPU, of which the engine 10 (run, one sample).
  The rest is today's bot code. Do not promise more than that.
- Result: accepted; rule 7 in bots.md.

### B8 (minor): arrival for `within` below 1

- The described way is right with two additions: hold sneak (it stops within a few hundredths and does not step off an
  edge), and give up after 60 ticks with `reached: false` and `distance_left`. It is the default path (`within` 0.6),
  so it is not a corner case.
- Shown to work with a target of 0.1: four goals, one on a one-block pillar 5 high near its edge, one in a block's
  corner: 0.01-0.09 off after 0-8 ticks more (run).
- GameTests: those four goals with `within` 0.1, asserting the distance and that the bot is still on the pillar; one
  goal whose exact point is inside a wall's collision box, asserting `reached: false`.
- Result: accepted; rule 8 in bots.md.

### B9 (minor): Nether GameTest, answer to the build thread

- GameTest's server has a Nether: `getLevel(Level.NETHER)` works, and `bot.spawn` takes `dimension` (run, 1.21.1; for
  26.x assumed, check). The test loads and forces its chunks, carves a room and calls `walk_to` with absolute
  positions.
- Cover: ceiling over the whole room; a lava strip in the floor with a gap; magma; a line of fire; a portal sheet with
  a gap (B3); soul sand. Assert arrival, health never below full, never inside a portal, dimension unchanged, 0 loads
  in the engine. All but the portal passed in 233 ticks (run).
- Add one `[x, z]` goal: with "any height" the bot must not need the bedrock roof.
- Result: accepted; rule 9 in bots.md.

### B10 (minor): the numbers read better than they are, or worse

- "Measured worst 27 ms" under Risks contradicts the 66.9 ms in the table. Say: 27 ms own CPU, more under a GC pause.
- 13 walks, 2 arrived: 400 blocks need at least 71 s even at a full sprint, so 55 s could not be enough. The time
  limit failed them, not the engine: all 11 were still getting on. New walks covered about 150-280 blocks in 55 s
  (from the log, taking the spawn as the start). So the default `max_ticks` 1200 is safe for roughly 150 blocks. Say
  so in the tool text.
- "A copy happens every 15-20 s per bot" is false for following: 20-25 searches in 440 ticks is about one a second.
  Give the follow cost, or copy a smaller radius when the target is near.
- One bot costs 0.95 ms when alone and 0.43 among eight; "about 0.45" is the warm figure.
- Result: the numbers and their wording are corrected in bots.md.

### B11 (minor): decisions the builder still needs

- `sprint`: today's default is false, the spike's is true, the file is silent. A course without sprint passed (run).
  Keep false, or change it on purpose with a changelog line.
- **Riding.** Today `walk_to` also steers a horse or boat, by holding forward. The engine cannot. Either keep the
  straight `WalkTo` for a riding bot, or refuse with "get off first"; do not delete it silently.
- `[x, z]` in flight: keep the present height. A `follow` that runs out of `max_ticks` while near: `reached: true`.
- All bots share one search worker, at most 2 s a search: with many bots and unreachable goals each waits its turn.
- `Wrong Y coordinate` and `Path ends within loaded chunks` go to the server log at info in the spike: make them
  debug.
- **Merge order:** add #747 (26.4.1). #751 is right as first: it adds 42 changed lines in `Steps.java`, none in
  `walk_to`.
- `AGENTS.md` asks for an "MIT-compatible licence" and for libraries in the jar rather than copied code. Name the
  exception there in the same PR, with the reason (no server artifact upstream).
- Result: all decided in bots.md, "Decided here"; riding keeps the straight walk, `sprint` stays false.

**Verdict: PASS. The build can start.** Vendoring is the right way and no ready alternative was missed. B1-B6 are
small changes that belong in the engine PR, each with its GameTest; B5's order comes first. B7-B11 go in along the
way. The flight PR is not touched by any of them. Still needed from Artem: a yes to the LGPL core in our repository
and jar.

## history.md

Checked against the run logs still on disk, by two runs of the critic's own on a dedicated server (NeoForge
21.1.268, the spike's jar, Neo-Ledger file 10511436), and by GameTests with the real loggers. Scripts and output are
in [spikes/history/critic](spikes/history/critic).

Confirmed:

- **The table is right.** Every cell of the six loggers' columns that was compared with its `*.jsonl` log matches: the
  chest with name and sword, stairs, sign, furnace, barrel, the TNT crater, the kept or overwritten bricks, our exact
  undo, and the crater growing from 60 to 84 after the logger's own undo.
- **Choice and shape.** Neo-Ledger over the same `LedgerApi` on every node, one module, our own writes. An LGPL-3.0
  API used `compileOnly` puts no duty on our jar (read). No better logger was found.
- **PR 2 is worth having.** The logger's own rollback overwrote a later block, and its undo changed the world further.
  It stays a second PR; PR 1 is useful alone and should not wait for it.
- **Published jar against public source.** The jar's 577 own classes all belong to classes in the public source of
  21.12.2026. None starts a process or uses network classes directly, and the only addresses are its docs and
  repository (run, scan of class files). The bytes were not compared with a build.
- **26.4.1 is already on main** (#747). The module compiles there with Ledger 1.3.26, `compat_ledger=X7HzR59t` (run).

### W1 (serious, PR 2): undo of a rollback misses the other half of a double chest

- Claim: "`undo {change}` takes it back exactly".
- Evidence (run): 5 diamonds were stolen from one half of a double chest. The rollback put them into the other half,
  because the logger fills the joined container from its first slot. Our undo restored only the half named in the row,
  so the 5 diamonds stayed. The same scenario with both halves robbed is exact, by luck.
- Change: before `ItemStep.apply`, call `beforeEdit` and afterwards `left` for both halves when the block is part of a
  double chest. Test with one half robbed, on the real module (W5).
- Result: accepted; rule 7 in history.md.

### W2 (serious, PR 2): marks in the logger outlive a failed or late rollback

- Claim: "any failure after `take` and before the first write calls `giveBack`".
- Evidence (run): with `save-off` (every backup does this) the logger waits until saving is on again. The call
  answered 503 after 10 seconds. After `save-on` the rows were marked although nothing had been written: the next
  rollback found 0 rows and did nothing. A server crash between marking and writing has the same result (read). A
  cancelled or failed job in the middle is not covered by the text either.
- Change, four small rules: (1) refuse at the start while the level's `noSave` is set, and say why; (2) if the call
  gives up waiting, attach `giveBack` to the late result; (3) write the query into the change's journal entry before
  `take`, with the change kept although empty, and mark there when writing is finished; (4) at server start, a change
  with a query and no such mark, and any job that failed or was cancelled, is reported as half done with "undo change
  N": the undo reverts what was written and gives the rows back.
- GameTests with the test source: a take that completes late, a job cancelled half way.
- Result: accepted; rule 8.

### W3 (serious, PR 2): undoing one rollback frees another's rows, and items double

- Claim: the only known edge is a rollback by `/ledger` in the same box.
- Evidence (run): rollback A over one chest (7 diamonds back), then rollback B over everything, then undo of B only.
  `giveBack` works by box and time, so it unmarked A's row too, while A still stood. The next rollback made 14
  diamonds out of 7. No other tool was involved.
- Change: after a `giveBack`, take again the queries of our other history rollbacks that still stand and overlap, and
  throw the returned rows away. Name the `/ledger` case in the notes. GameTest: exactly this order.
- Result: accepted; rule 9.

### W4 (serious, PR 2): container rows can load chunks on the server thread

- Claim: "no chunk is loaded synchronously", tested with `testSource`.
- Evidence (read): `ItemStep.apply` calls the logger's `getInventory`, which uses `world.getBlockState` and
  `getBlockEntity`. The container step runs after the last `BuildJob`, and a finished job has released its chunks
  (`BuildJob.release`). A container row far from players then loads its chunk in the tick. A test source would never
  show it.
- Change: the "small `Job`" for containers takes its own lease of those chunks, works inside the tick budget, and
  checks `getChunkNow` before each row (both halves of a double chest). Rows whose chunk is not ready count as not
  done.
- Result: accepted; rule 10.

### W5 (serious, both PRs): the real module can run in GameTest

- Claim: "`LedgerHistory` itself cannot run in GameTest".
- Evidence (run): with the 1.21.1 node on NeoForge 21.1.268 and Neo-Ledger and Kotlin for Forge as
  `devtestRuntimeOnly`, the logger starts on the GameTest server. A test read and took real rows through
  `LedgerHistory`, and the whole suite passed: 354 tests. On 26.3-fabric nothing has to be raised: with Ledger and
  Fabric Language Kotlin the same test passed.
- Change: add the real-module GameTest on both. It covers states and names on 26.x, `broke` rows, W1 and changes in
  the logger's API. Wait for rows with `thenWaitUntil`, not a fixed number of ticks: idle GameTest ticks are far
  shorter than 50 ms.
- Raising the version: `neo_version` is also the minimum an owner must have (`neoforge.mods.toml` template, line 29).
  Split it into a build version (21.1.268) and an unchanged minimum (21.1.264), so that no owner has to update.
- Result: accepted; rules 1 and 2.

### W6 (serious, installing): "1.3.5" names four different jars

- Claim: "Neo-Ledger 1.3.5".
- Evidence (read): the changelog lists 1.3.5 of 02.12, 11.12, 19.12 and 21.12. The one before the last crashed servers
  through fake players, the one before that left dead players at 0 health. The tested file is one day old and had 9
  downloads when the page was read.
- Change: name the file everywhere, also in the text a server without a logger gives: CurseForge file 10511436,
  uploaded 21.12.2026, SHA-1 `6797237521facb6cbf0f04102796d4e62075a7df`. Pin that file in the pack. Artem's question
  should say plainly: one author, no code review, 20 days old, first on a copy, and a world backup before it goes
  live. He can take PR 1 without installing anything yet.
- `cursemaven.com` is a third-party proxy, used only at compile time by our build. `exclusiveContent` limits it to one
  group, which is right. Add the file's checksum to Gradle's dependency verification if that is cheap; otherwise say
  that the build trusts it.
- Result: accepted; rule 6 and Artem's question 1.

### W7 (minor, PR 1): who may read "own claim"

- Evidence (read): `Claims.claimedFor` is true for everyone who may build in the chunk now, party members included.
  The history has no claim date. So a player who claims a chunk that was someone else's, or a hidden base nobody
  claimed, reads who did what there before. Rows carry names, times and block positions inside the box, never places
  outside it.
- Change: the rule may stay, but put this consequence into Artem's question 2 and into `privacy.md`. In this path
  answer only block and container rows, no deaths, drops or mob kills. `own_changes` lists only changes the asker may
  see.
- Result: accepted; rule 4 and Artem's question 2.

### W8 (minor, PR 1): lit TNT does name the player

- Claim: the note should say that "`tnt` does not say who lit it".
- Evidence (run): TNT the bot lit with flint and steel gives rows shown as `@tnt (Thief)`. Only TNT lit by redstone
  has no player, as in the spike's scenario.
- Change: correct the note. "What did Thief do" then includes that crater, which is what an admin wants. Check it on
  Fabric's Ledger, which may differ.
- Result: accepted; rule 5.

### W9 (minor, PR 1): limits and errors of a read

- The futures finish on the logger's threads, so a `LinkageError` there arrives inside the future. Handle it there
  (`handle` or `whenComplete`), not only with `try` around the call.
- Give a read a time limit, and one running history call per agent: each question counts all matching rows first, and
  500 rows are 50 pages.
- State what happens if the count is right but the page changes meanwhile: new rows move pages. Fixing `until` at the
  first page is enough; PR 2 does this already.
- Result: accepted; rule 3.

### W10 (minor): doubled items, and order of work

- The answer does say that dropped and taken copies stay. Make it useful: list what was put back that a player had
  taken, with the player and amount, so that the admin can ask for it. The rows have both.
- `unsupported 2` are the thief's own drops. Call them "dropped items, not taken back", so that nobody looks for a
  fault.
- Merge order: PR 2 after #748, which changes `Undo.java` and `Journal.java`, not only "after bug #575". PR 1 meets
  #749 in `Api`, `Tools` and `MethodNodes`; the second one to merge resolves it.
- Nodes: add `26.4.1-fabric` to the table with the id above. #756 adds 26.4.1 NeoForge: Neo-Ledger has no build for it
  (up to 26.3, read), so that node has no `compat_ledger` for now.
- Result: accepted; rule 11, the order and the node table.

**Verdict: PASS, with changes.** The choice, the reading lever and the way of rolling back are right, and the evidence
is real. PR 1 can start now and takes in W5 to W9. PR 2 can start after #748 and must include W1 to W4, each with its
test. Installing on the live server waits for Artem's word, with W6 in the question.
