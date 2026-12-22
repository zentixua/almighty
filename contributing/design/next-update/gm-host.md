# GM host: install and start with one command (#742)

Marks: (run) done here on 2026-12-22, Ubuntu 24.04, kernel 6.18, Node 22.24; (read) in the named source; (assumed).
Not run at all: Windows, macOS, WSL2, Podman, a real panel, a real server, any real model call.

## What an owner gets

In the server's folder, with Node.js 22.12 or newer installed:

```sh
npx almighty-gm-host@<mod version>
```

The first run finds the server's address and token by itself, asks two questions (how to pay for the model, the most
dollars an hour), saves the answers and starts. Later runs ask nothing. The same command works on Windows, Linux and
macOS. The server names it, with the right version, while no host is connected.

| Where the host runs | One command | Box (shell, files, open web for minds) |
|---|---|---|
| Linux | yes | after `sudo apt install bubblewrap socat ripgrep`, which the host prints when it is missing |
| Windows, native | yes (PowerShell: `npx.cmd`) | no: minds keep the bridge, and the owner sees why |
| Windows with WSL2 | yes, inside WSL2 | as on Linux (read; not run) |
| macOS | yes | no, as today |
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
   - an API key, or Enter for this user's own Claude Code sign-in (no boxes then: a relay cannot use that sign-in);
   - dollars per hour, 5 suggested.
   Without a terminal it asks nothing and fails with what is missing, as today, so services never hang.
3. **The box as today.** Kept where it can be built. Where not, minds keep the bridge, and the reason is in the host's
   first lines, in `/almighty minds` and in each mind's instruction (this path works already, run below).
4. **The server says it.** `/almighty minds` with no host connected prints the command with the mod's own version.
5. **Autostart.** `almighty-gm-host service` prints today's hardened systemd unit with this machine's paths filled in;
   the owner pipes it to `sudo tee`. Windows and macOS get one documented line each (`schtasks /Create /SC ONLOGON`, a
   LaunchAgent). No service manager of ours.
6. **Update:** run the command with the new version. npx keeps the exact version it has, so its Claude Code stays at the
   install date; the service installs into its own folder and keeps today's daily SDK update. **Uninstall:** delete the
   settings folder and the service.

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
  The owner runs it with their own token, but this reads as a grey area at best, and it exists today. So setup asks for
  an API key, never for a subscription token. See the question below. (read; the reading of the terms is ours)
- Our code is GPL-3.0-only and imports the SDK, which is not free software. Harmless while we ship only our part; a
  second reason against an image.

## Changes

| Where | What | Lines, roughly |
|---|---|---|
| `mcp/gm/host/package.json`, `config.ts`, `box.ts` | package contents, two paths, budget from setup | 30 |
| `mcp/gm/host/src/setup.ts` (new), `main.ts` | first run, `--server`, `service` | 200 |
| `scripts/pack_gm_host.sh` | deleted | -57 |
| `.github/workflows/build.yml` | pack, check from the packed file, publish step; a Windows job | 50 |
| `command/AlmightyCommand.java` (`minds`) | the command to run when no host is connected | 5 |
| `docs/install/gm-host.md`, `reference/gm-host.md`, `updating.md`, `uninstalling.md`, `hosting.md`, both languages | mostly shorter | net less |

No new right, no new server setting.

## Tests

- CI installs the packed `.tgz` into an empty folder and runs `--check` against a fake bridge, as a user who may build
  boxes. This would have caught both path faults.
- `setup.test.ts`: finds a server folder, asks when there is none, second run silent, no terminal means no questions,
  file modes, budget default.
- A `windows-latest` job: the host's tests without the box ones, then the packed file against the fake bridge. This is
  the first real evidence for Windows and must be green before the docs name it.
- By hand once: a real Windows PC with a real key.

## Size, risks, order

Size **M**, about 280 lines of code plus tests. No spike result blocks it.

- PR 1: the package, the two paths, the packed-file check, the Windows job. Useful even without publishing.
- PR 2: first run, `service`, the line in `/almighty minds`, docs.
- Then the first publish, on Artem's word.

Risks: Windows is unproven until PR 1's job runs. Download is about 210 MB, 404 MB unpacked. A PowerShell that forbids
scripts refuses `npx`, hence `npx.cmd` (assumed). An npm name of ours becomes something to protect: publish only from
CI by trusted publishing, no stored token, two-factor sign-in on the account.

## Related issues

- #637 (on `public` the owner's mind gets no box): current code computes powers from the mind's owner
  (`policy/Gate.java:438`), not from the agent's floor. Looks fixed; read only, needs one GameTest before closing.
- #696 (boxes may upload anywhere): independent of installing. New fact: `sandbox-runtime` 0.0.84 has read and write
  rules per request (a read is GET or HEAD), so "read anywhere, upload nowhere" is possible without code of ours, at the
  price of the runtime opening TLS inside the box. The host pins 0.0.83, whose README has no such rules. (read)

## Needs Artem's word

1. **Publish `almighty-gm-host` on npm** (the name was free today, 404). Recommend yes: without it there is no single
   command. Until then the release's `.tgz` works with `npx -p <file> almighty-gm-host`.
2. **Boxes with a subscription token.** Recommend: API key as the documented way, nothing new built for subscriptions,
   and a question to Anthropic before the docs promote `CLAUDE_CODE_OAUTH_TOKEN` for boxes any further.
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
