# Critic's findings

One fresh critic, 2026-12-22, who designed none of this. Marks: (run) done by the critic here, (read) in the named
source, (assumed) neither. Order: gm-host.md, STALE-ISSUES.md; then bots.md, history.md when they are ready.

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
