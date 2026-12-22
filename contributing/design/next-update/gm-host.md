# GM host: install and start with one command (#742)

Marks: (run) done here on 2026-12-22, Ubuntu 24.04, kernel 6.18, Node 22.24; (read) in the named source; (assumed).
Not run at all: Windows, macOS, WSL2, Podman, a real panel, a real server, any real model call.

## What an owner gets

In the server's folder, with Node.js 22.12 or newer installed:

```sh
npx almighty-gm-host@<mod version>
```

The first run finds the server's address and token by itself, asks for an API key and the most dollars an hour, saves
the answers and starts. Later runs for the same server ask nothing. The command is the same on every system; only
Linux was run, so the docs name Windows and macOS only once their CI jobs are green. While no host is connected the
server names the command, with the right version (before the npm publish: the release's command below).

**From the GitHub release alone, without npm publishing** (run on npm 12 with the spike package and `--help`): download
the file into the server's folder first. npm 12 refuses the URL itself (`EALLOWREMOTE`, run).

```sh
npx -y -p ./almighty-gm-host-<version>.tgz almighty-gm-host
```

npm 12 also skips dependencies' install scripts. The package needs none: it installs and starts with them off (run).

| Where the host runs | One command | Box (shell, files, open web for minds) |
|---|---|---|
| Linux | yes | after `sudo apt install bubblewrap socat ripgrep`, which the host prints when it is missing |
| Windows, native | yes (PowerShell: `npx.cmd`; needs its CI job) | no: minds keep the bridge, and the owner sees why |
| Windows with WSL2 | yes, inside WSL2 | as on Linux (read; not run) |
| macOS | yes (assumed; needs its CI job) | no, as today |
| Self-hosted panel (Pterodactyl, Pelican) | yes, as a second "server" with a Node.js image | no: Wings gives no way to allow it |
| Paid hosting without Node.js | run it at home against the bridge | depends on the home machine |

"No box" is not a broken GM: minds still see, build, run rules and bots through the bridge. They lack only their own
shell, files and WebFetch (`mcp/gm/host/README.md`, "What a mind may use").

## Current state

- Six manual steps today: Node, unpack, `npm ci`, packages, `host.toml`, systemd (`docs/install/gm-host.md`). (read)
- The release ships a tarball made by `scripts/pack_gm_host.sh`, attached by `.github/workflows/build.yml:316`; the
  package is `private` (`mcp/gm/host/package.json`). (read)
- The host is already an npm package with a `bin`. **Published as it is, it would not work.** `npm pack` puts sources
  and tests in and leaves the plugin out (run). Two paths assume the repository's layout:
  - `src/config.ts:71` looks for the plugin five folders up;
  - `src/box.ts:21` (`PACKAGES`) expects `node_modules` under the package, while npx puts packages beside it. Every
    box then fails: `apply-seccomp: No such file or directory` (run, below). A two-line fix passes the whole check.
- The mod needs no new way to hand over the token: `config/almighty/token` exists from the first start, and the port is
  in `config/almighty-common.toml`. Sign-in by code cannot issue it: `SignIn.approve` refuses the name `gm`
  (`mcp/signin/SignIn.java:383`), and only `[minds] host_agent` may call `host.*` (`MindMethods.java:260`). (read)
- The default budget is 0, no cap (`src/config.ts:68`): wrong for a one-command start. (read)

What is POSIX-only in `mcp/gm/host/src` (read; none of it was run on Windows):

| Place | On Windows |
|---|---|
| `box.ts:211` | the probe refuses anything but Linux, so the rest of `box.ts` and `box-run.ts` (`:` in PATH, process groups at 144, `/proc` at 327) is never reached. Its fix text should name WSL2 |
| `leftovers.ts` | reads `/proc`: finds nothing. After a hard kill of the host an old `claude.exe` may finish its turn beside the resumed one. Same on macOS today |
| `main.ts:98` | SIGTERM does not arrive; Ctrl+C does. A hard stop is safe for state: writes are atomic (`state.ts`) |
| `control.ts:33-67` | Unix socket; off by default. Leave it |
| `state.ts`, modes 0600/0700 | ignored; the user profile's own access list protects the files |

## Chosen way

**One npm package, `almighty-gm-host`, run with `npx`. No image, no executable, no installer.**

Ready parts: npm and npx; the Agent SDK (0.3.355), which already brings Claude Code for Windows, macOS and Linux, x64
and arm64, as optional packages; `process.loadEnvFile` and `readline` from Node; `smol-toml`, already a dependency. No
new dependency. The mod's jar does not grow.

1. **Package.** The plugin goes inside; `files` lists `dist/src`, the plugin, the example settings and the unit; both
   paths are fixed; the version is the mod's. The release attaches this same `.tgz` in place of the tarball, and
   `pack_gm_host.sh` with its folder layout is deleted.
2. **First run** (`setup.ts`), only without settings and in a terminal:
   - `config/almighty/token` in the current folder, or in `--server <folder>`: address and token file come from there.
     Nothing secret is copied, and the existing rule that boxes cannot read the server's folder applies by itself;
   - otherwise it asks for the bridge's address and the token (hidden input, stored for this user only);
   - an API key. A blank answer is not offered as an equal choice: setup then names the sign-in Claude Code found
     (`authMode`), says that boxes need a key, and links Anthropic's legal page (see Licences);
   - dollars per hour, 5 suggested.
   A Linux owner running as root is told before the key question that boxes need an ordinary user.
   Without a terminal it asks nothing and fails with what is missing, as today, so services never hang.
   Settings: `~/.almighty-gm-host/host.toml`; state: `~/.local/state/almighty-gm-host`, as today.
   **A second server on one machine:** when the token file in the current folder (or `--server`) is not the saved
   `token_file`, it stops and says: these settings are for server A; for B give `--config <file>` with its own
   `state_dir`. It never starts a second host on A's state.
3. **The box as today.** Kept where it can be built. Where not, minds keep the bridge, and the reason is in the host's
   first lines, in `/almighty minds` and in each mind's instruction (this path works already, run below).
4. **The server says it.** `/almighty minds` with no host connected prints the command with the mod's own version. Until
   the package is on npm it links the install page: `npx almighty-gm-host@<version>` would be a 404.
5. **Autostart on Linux: today's systemd units, shipped in the package.** No `service` command. Unit names,
   `/etc/almighty` and the state folder stay; only the program's path changes:
   - `/srv/almighty`, filled by `npm install --omit=dev ./almighty-gm-host-<version>.tgz`;
   - host unit: `WorkingDirectory=/srv/almighty`, `ExecStart=/usr/bin/node
     /srv/almighty/node_modules/almighty-gm-host/dist/src/main.js --config /etc/almighty/host.toml`;
   - update unit: `WorkingDirectory=` and `ReadWritePaths=/srv/almighty`, its command unchanged. In this layout it moved
     the SDK from 0.3.352 to 0.3.355 on npm 10 and 12 (run). systemd itself and boxes under the unit: not run, one
     manual start before release.
   Windows (`schtasks /Create /SC ONLOGON`) and macOS (a LaunchAgent) get a documented line only after one real try.
6. **Update:** run the command with the new version, or the systemd steps below. **Uninstall:** delete the settings
   folder, the state folder and the units.

### Existing alpha.4 installs under systemd

Decided by the lead: no migration code, one section "Update the GM host" in `docs/install/updating.md` (both languages):

1. `systemctl stop almighty-gm-host almighty-gm-host-update.timer`.
2. If `host.toml` is still in `/srv/almighty/mcp/gm/host`, move it to `/etc/almighty/`. Remove a `plugin_dir` line that
   points at `/srv/almighty/plugin`: the plugin is inside the package now.
3. Delete `/srv/almighty/mcp` and `/srv/almighty/plugin` (a git clone: use a new empty folder instead).
4. `cd /srv/almighty && npm install --omit=dev ./almighty-gm-host-<version>.tgz`.
5. Copy the units from `node_modules/almighty-gm-host/` to `/etc/systemd/system/`, put your own values back (token path,
   `InaccessiblePaths`, `CPUAffinity`, memory), `systemctl daemon-reload`, start both.
6. `/etc/almighty/host.env` and `/var/lib/almighty-gm-host` stay: every mind resumes. Later updates: steps 1, 4, start.

## Remote server and panels

- SSH: tunnel, then the same command at `http://127.0.0.1:25650` (`docs/admin/hosting.md`). Token pasted once.
- Paid hosting: the bridge needs its own HTTPS and a spare port. If the host offers neither, there is no safe way.
- Pterodactyl's Wings hard-codes `no-new-privileges`, a read-only root and a list of dropped capabilities, and sets no
  seccomp option ([container.go](https://github.com/pterodactyl/wings/blob/develop/environment/docker/container.go),
  lines 320-325) (read). With those flags the host starts and answers, without boxes (run, below).

## Boxes per system, from today's sources

- **Linux:** bubblewrap and socat. Ubuntu 24.04 needs an AppArmor profile for `/usr/bin/bwrap`; Claude Code's docs now
  give a ready one ([troubleshooting](https://code.claude.com/docs/en/sandbox-troubleshooting)). Prefer it to our
  current advice to switch the restriction off for the whole machine. (read)
- **Windows native:** Claude Code's docs say "Not supported" ([setup](https://code.claude.com/docs/en/setup)). The
  runtime we use, `sandbox-runtime` 0.0.84, has a Windows **alpha** (its README, "Windows (alpha)"). Not for us yet:
  - one sandbox account per machine, so any box can read another box's folder: minds would read each other;
  - its network fence can be passed by code written to pass it, and system `curl` and PowerShell cannot use HTTPS;
  - it needs an administrator prompt.
  A second backend, on Microsoft's MXC, is marked experimental. Look again when either leaves that state.
- **macOS:** the runtime uses Seatbelt, but our probe, memory watch and leftovers read `/proc`. Not in this update.

### Boxes inside Docker (run)

The check from a non-root user in an Ubuntu 24.04 image (`spikes/gm-host/Dockerfile`), host on cgroup v1, no AppArmor:

| `docker run` with | Boxes |
|---|---|
| nothing | no: `unshare -Ur true` failed |
| `seccomp=unconfined` | no: `Can't mount proc on /newroot/proc` |
| `systempaths=unconfined` | no: `unshare` failed |
| both | **yes**, all six box checks |
| `systempaths=unconfined` and Docker's own profile plus 7 calls | **yes** |
| the same, `--cap-drop ALL`, `no-new-privileges` | **yes** |
| Wings' flags | no: `unshare` failed |
| both, as root | no: the host refuses root |

The seven calls: `clone clone3 unshare setns mount umount2 pivot_root`, allowed by one rule added on top of
[Docker's default profile](https://github.com/moby/profiles/blob/main/seccomp/default.json). The runtime's own switch
for containers, `enableWeakerNestedSandbox`, "considerably weakens security" (its README): not used.

## Rejected

- **Our own container image.** It does not give one command: boxes need two security flags and a seccomp file, and
  panels allow neither. It measured 1.25 GB on disk, 362 MB compressed, and would need rebuilding with every SDK. It
  also makes us a distributor of Claude Code (below). An owner who wants a container runs the npx line in
  any Node image.
- **One executable** (`bun build --compile`, Node SEA). Built in 1.3 s, 110 MB, then failed twice (run): no plugin, and
  the box runner cannot start, since the host starts `node box-run.js`. Claude Code (326 MB on Linux, 328 MB on
  Windows) must be embedded and unpacked. Six unsigned files per release; Node calls SEA "Active development".
- **winget, scoop.** They need that executable or an installer. Good for Node: `winget install OpenJS.NodeJS.LTS`.
- **The mod starts the host.** The server's machine often has no Node, the host would share the server's user and die
  with it, and process care would move into the jar.
- **Pairing by code** (OAuth device flow, RFC 8628). The proper way if pasting a token proves a problem, but about 100
  lines of Java for remote hosts only, which paste one line once. Not now.

## Licences

- The SDK's licence file reserves all rights and points to Anthropic's legal page. (read)
- [Legal and compliance](https://code.claude.com/docs/en/legal-and-compliance) allows preinstalling Claude Code in a
  product under the Commercial Terms if the binary is unmodified, no sign-in method is removed, and each end user pays
  with their own credential. Our npm package contains none of it: npm fetches it from Anthropic for the owner. (read)
- The same page: developers may not "collect, store, or intermediate Claude.ai credentials", nor route requests through
  subscription plans on behalf of users. Our relay adds `CLAUDE_CODE_OAUTH_TOKEN` to a box's calls (`src/relay.ts`).
  The owner runs it with their own token, but this reads as a grey area at best, and it exists today. The same doubt
  covers a host **without** boxes on the owner's plan: it answers other players, and plan limits assume "ordinary,
  individual usage". So setup asks for an API key. See the question below. (read; our reading, not legal advice)
- Our code is GPL-3.0-only and imports the SDK, which is not free software. Harmless while we ship only our part; a
  second reason against an image.

## Changes

| Where | What | Lines, roughly |
|---|---|---|
| `mcp/gm/host/package.json`, `config.ts`, `box.ts` | package contents, two paths, budget from setup | 30 |
| `mcp/gm/host/src/setup.ts` (new), `main.ts` | first run, `--server`, the second-server check | 180 |
| the two systemd units | paths as above, inside the package | 6 |
| `scripts/pack_gm_host.sh` | deleted | -57 |
| `.github/workflows/build.yml` | pack, check from the packed file; Windows and macOS jobs | 50 |
| `command/AlmightyCommand.java` (`minds`) | the command to run when no host is connected | 5 |
| `docs/install/gm-host.md`, `reference/gm-host.md`, `updating.md`, `uninstalling.md`, `hosting.md`, both languages | mostly shorter | net less |

No new right, no new server setting.

## Tests

- CI installs the packed `.tgz` into an empty folder and runs `--check` against a fake bridge, as a user who may build
  boxes. This would have caught both path faults.
- `setup.test.ts`: finds a server folder, asks when there is none, second run silent, no terminal means no questions,
  file modes, budget default; another server's folder stops with the message and starts nothing.
- GameTest for #637: on preset `public` the owner's own mind keeps its powers (the fix has no test).
- A `windows-latest` job: the host's tests without the box ones, then the packed file against the fake bridge. This is
  the first real evidence for Windows and must be green before the docs name it.
- By hand once: a real Windows PC with a real key.

## Size, risks, order

Size **M**, about 280 lines of code plus tests. No spike result blocks it.

- PR 1: the package, the two paths, the packed-file check, the Windows job. Useful even without publishing.
- PR 1 is being built as #750. It changes the release file but not `docs/install/`, so **PR 2 must merge before any
  release**.
- PR 2: first run, units, the line in `/almighty minds`, docs with the alpha.4 section.
- The first publish, only on Artem's word, needs a person: trusted publishing requires that the package exists
  ([npm trust](https://docs.npmjs.com/cli/v12/commands/npm-trust)). Order: drop `private` from the packed copy; Artem
  signs in and runs `npm publish <the release's .tgz> --tag latest` (npm 12 refuses a pre-release without `--tag`, run);
  set the trusted publisher, which expires unless a publish follows within 2 days; from then on CI publishes, with
  `--tag`. Then `/almighty minds` prints the npx command.

Risks: Windows is unproven until PR 1's job runs. Download is about 210 MB, 404 MB unpacked. A PowerShell that forbids
scripts refuses `npx`, hence `npx.cmd` (assumed). `npx` and `npm install <tgz>` check no lock file, unlike today's
`npm ci`: `@<version>` pins our package, while about 110 others float within their ranges and run as the user who can
read the `gm` token. An npm name of ours becomes something to protect: publish only from
CI by trusted publishing, no stored token, two-factor sign-in on the account.

## Related issues

- #637 (on `public` the owner's mind gets no box): current code computes powers from the mind's owner
  (`policy/Gate.java:438`), not from the agent's floor. Fixed and closed, but untested: the GameTest goes into PR 2.
- #696 (boxes may upload anywhere): independent of installing. New fact: `sandbox-runtime` 0.0.84 has read and write
  rules per request (a read is GET or HEAD), so "read anywhere, upload nowhere" is possible without code of ours, at the
  price of the runtime opening TLS inside the box. The host pins 0.0.83, whose README has no such rules. (read)

## Needs Artem's word

1. **Publish `almighty-gm-host` on npm** (the name was free today, 404). Recommend yes: without it there is no single
   command. Until then the release's `.tgz` works with `npx -p <file> almighty-gm-host`.
2. **The owner's Claude subscription**, both as a box's `CLAUDE_CODE_OAUTH_TOKEN` and as a plain sign-in without boxes.
   Recommend: the API key as the documented way, nothing new built for subscriptions, and a question to Anthropic
   before the docs promote either further.
3. **No image of ours.** Recommend agreeing; reopen if owners ask.
4. **Suggested cap of 5 dollars an hour** in setup. Recommend yes; the owner can type 0.

## Evidence

Files in `spikes/gm-host/`: `pack-npm.sh` (the package with the two fixes), `fake-bridge.mjs`, `setup.mjs` (first run),
`Dockerfile` (its base `noble-min` is a plain debootstrap of Ubuntu 24.04 with the three packages: Docker Hub refused
this machine's pulls). The host's code is current main, built unchanged; only the two
paths are patched in the packed copy.

```text
$ npx -y -p almighty-gm-host-0.0.0-spike.0.tgz almighty-gm-host        # clean user, empty cache, no settings
almighty-gm-host: no token: set token_file (or ALMIGHTY_TOKEN_FILE, ALMIGHTY_TOKEN)      real 0m27.7s
~/.npm/_npx 404M, ~/.npm/_cacache 211M; our own package: 122 kB
$ … --check        # plugin path fixed, PACKAGES as in main
FAIL box: a canary box starts … sandbox-runtime/vendor/seccomp/x64/apply-seccomp: No such file or directory
$ … --check        # both paths fixed: bridge, plugin and all box checks ok, exit 0; 12.4 s with a warm download cache
$ npx --offline … --help                                               # from the cache, no network: 6.1 s
$ … (bwrap hidden)
almighty-gm-host: NO BOXES, minds keep the bridge only: bubblewrap (bwrap) not found: install it …
bridge received: host.limit {"reason":"workspace","detail":"bubblewrap (bwrap) not found: …"}
$ cd <server folder> && printf 'fake-key\n\n' | node setup.mjs <package> --check
Server: …/srv (bridge port 25650) … Saved …/.almighty-gm-host/host.toml, then every check ok
second run: no questions, 1.3 s
$ npm install --os=win32 --cpu=x64 …     # on Linux: only shows what npm would install on Windows
@anthropic-ai/claude-agent-sdk-win32-x64/claude.exe 328425120 bytes, tree 406M; darwin-arm64: 417M
```

Also read on 2026-12-22: [Agent SDK](https://code.claude.com/docs/en/agent-sdk/overview),
[sandbox environments](https://code.claude.com/docs/en/sandbox-environments),
[SDK in one executable](https://code.claude.com/docs/en/agent-sdk/typescript#compile-to-a-single-executable),
[npm trusted publishing](https://docs.npmjs.com/trusted-publishers),
[Node SEA](https://nodejs.org/api/single-executable-applications.html).
