# One-step install: spike (2 January 2027)

Can an owner install Almighty with one command and have the game master start by itself? **Yes, on Linux, Windows,
macOS, in the four Java panel images tried and in single player.** What does not follow by itself: boxes in panels and on Windows, boxes for a
subscription signed in with `claude auth login`, and a clear right to pass that sign-in's code through the game.

Marks: **(run)** done in this spike; **(read)** in the named source; **(thought)** our reasoning. No real model was
called: Claude Code ran against a stand-in on a local port that starts an answer and never ends it.

## The design that was tested

The brief's design (the mod downloads Node.js and the host) was replaced on the same day: CurseForge forbids it. Its
[policy](https://support.curseforge.com/support/solutions/articles/9000305672-code-and-file-safety-policy) says "DLLs,
scripts, and programs must not be downloaded at runtime", but programs already on the computer "can be invoked, only if
needed for the mod's functionality" (read). So:

- **The install command** (`install.sh`, `install.ps1`) fetches Node.js 22.24.0 (pinned, sha256 checked) into
  `~/.almighty-gm-host/runtime` and hands over to `install.mjs`, one code for every system: the host package with
  install scripts off; in a server's folder the Almighty jar for its game and loader, on Fabric also Fabric API; on
  Linux what boxes need.
- **The mod** (`HostRuntime.java`, 108 lines of plain Java) looks in `<server>/almighty-host/runtime`, then in the
  user's own folder, starts `launch.mjs` with the server, stops it with the server, starts it again when it dies. It
  downloads nothing.
- **The launcher** (`launch.mjs`) belongs to the host. It brings the host to the jar's version, removes versions no
  server needs, and becomes the host. It ends when its stdin closes: the system closes that however the server ends.

The mod side ran as a companion mod beside the released Almighty jar (alpha.6, alpha.7), not inside it.

## The answers

| # | Question | Answer | Numbers (run) |
|---|---|---|---|
| 1 | Linux without Node | **Works** | Install 8 s. Connected 0.4 s after the server is up (10.8 s from its start command, later starts 10 s). 215 MB for the host and 57 MB for Node.js downloaded, 528 MB on disk. Idle host 91 MB, each busy Claude Code 165 MB more |
| 1 | Stop, `kill -9`, JVM crash | **Clean** | Nothing of the host left after 0.0 s, 0.3 s, 0.2 s; the next start is clean |
| 1 | Server and host killed in one moment | **One Claude Code stays** until its turn ends or the next start | Linux: the next start ends it (`leftovers.ts`). macOS: nothing does. Windows: none stayed |
| 2 | Windows | **Works** | Install 72 to 115 s, nearly all of it npm writing 12,000 small files; the same tree from one archive unpacks in 9 to 13 s. Connected 0.4 s after the server is up. Idle host 67 MB. Clean after stop and kill |
| 2 | macOS, Apple and Intel | **Works** | Install 12 s and 26 s. Connected 0.8 s after the server is up (Apple). Clean after stop, kill, crash |
| 3 | Pterodactyl and Pelican, java_21 and java_25 | **Works, without boxes** | A 48 MB archive: first start connected after 16.4 s (the launcher fetched the host), then 9.5 s. All four images are Ubuntu (glibc), none is musl |
| 3 | musl | **Works after one package** | Node.js's musl build needs `libstdc++`, which Alpine lacks; Claude Code's own musl binary starts without it |
| 4 | Single player | **Works** | World A, world B, world A, quit: one host each time, connected 0.7 s after the world opened, gone 24 to 34 ms after it closed |
| 5 | Boxes, host as the server's child, Ubuntu 24.04 | **Work after one sudo step** | Missing: three packages and one AppArmor profile. The step took 6 s. Carried along without sudo, AppArmor still refuses |
| 5 | Can a boxed mind reach the server or the token | **No** | Same user, yet neither the folder nor the token exists inside; the server's process is invisible |
| 6 | Boxes on macOS | **Possible, a small change** | The host's existing boundary held on macOS, with nothing installed. Only our checks and two watches are tied to Linux: about 150 lines (estimate) |
| 7 | Updating | **Works** | New jar in `mods/`, restart: connected after 16.2 s on Linux, 27.6 s on macOS, 113 s on Windows (npm again). Settings and session kept, old version removed |
| 8 | Signing in from the game or console | **`claude auth login` works without a terminal**, up to the code | Prints the link, opens the browser on a PC, reads the code from its input. `claude setup-token` prints nothing without a terminal |

## 1. Linux

```text
$ curl -fsSL <address>/install.sh | bash          # in the server's folder, no node in PATH
Node.js 22.24.0 for linux-x64
mods/almighty-1.0.0-alpha.6+1.21.1-neoforge.jar (1.21.1, neoforge)
almighty-host: host 1.0.0-alpha.6 installed in 6.0 s, 215 MB downloaded, 392 MB on disk
Done. Start the server: the game master starts with it.
real 0m8.416s

[spike 11.2s] host started, pid 2443
[spike 11.6s] host connected
/almighty minds: Almighty minds: 0 (host connected) | No workspace boxes: bubblewrap (bwrap) not found …
idle host: node rss 91 MB
a mind is busy; processes: [(2443, 'node', 94), (2476, 'claude', 164)]
after stop: no process of the host left after 0.0 s
after kill -9 of the server: no process of the host left after 0.3 s
after a JVM crash (SIGSEGV): no process of the host left after 0.2 s
host ended with 137, again in 1000 ms          # the host alone killed: back after 1 s, its old Claude Code ended
after both were killed: STILL THERE after 15 s: [(3469, 'claude')]
next start: [(3578, 'node'), (3614, 'claude')]  # the old one is gone
```

On macOS the host killed alone left its Claude Code working beside the new one. The mod can end it: it notes the host's
descendants while the host lives and ends them when it dies (run on macOS: `ending what it left: 3207`). For both killed at once the host should write down the processes it starts
and end them at its next start, on every system, in place of reading `/proc`.

The installer recognised NeoForge 1.21.1, Fabric 1.21.1 and Fabric 26.4.1 servers from their own files; for the last
it put in the Almighty jar and Fabric API, for Fabric 1.21.1 it said there is no jar (run). NeoForge 26.x and a folder
where the server never ran were not tried. Two installs at one moment collided once; after the fix
two servers asking for the same version at once both started (run).

## 2. Windows and macOS

GitHub's `windows-latest` (PowerShell 5.1), `macos-15` (Apple) and `macos-15-intel`, with Node.js out of PATH. On
Windows a hard-killed host took its Claude Code with it every time. Antivirus on a home PC, a user without
administrator rights and a PowerShell that forbids scripts were not tried; `irm … | iex` runs no script file (thought).

## 3. Panels

Flags as Wings sets them (`environment/docker/container.go`, read): read-only root, `no-new-privileges`, ten dropped
capabilities, `/tmp` of 100 MB, 512 processes, 4 GB of memory; with the host network, unlike Wings.

- **The archive.** The whole host is 227 MB as `.tar.gz`, 165 MB as `.tar.xz`. Wings' default upload limit is 100 MiB
  in both panels (read), so neither goes through the file manager. Node.js and the launcher alone are 48 MB as `.zip`; the launcher fetches the
  rest at the first start. That is the archive to ship. A panel without internet access needs the whole one over SFTP.
- **Lost permissions.** Wings keeps the executable bit (read). With it removed by hand the mod restored it and the
  host started (run).
- **Boxes:** `unshare: Operation not permitted`. The panel gives no way to allow them.
- **Memory.** The host and its minds count toward the server's limit: 91 MB idle, about 260 MB with one mind. An egg that gives
  Java 95 % of the limit leaves no room for that, and the system may kill the container. Not run at the limit.

A real panel was not used.

## 4. Single player

```text
[spike] opening A … host started, pid 3574 … host connected … [spike] leaving A … host stopped in 24 ms, exit 0
[processes] hosts running: 0
[spike] opening B … host started, pid 3790 … host connected … host stopped in 31 ms, exit 0
[spike] opening A … host started, pid 3986 … host connected … host stopped in 34 ms, exit 0
nothing of the host left after the game
```

NeoForge 1.21.1 client on Linux, `bridge.integrated = true` set beforehand. It is off by default, so "the maximum at
once" needs that default changed. A launcher from Flatpak may not see the user's folder (thought, not run).

## 5. Boxes on Ubuntu 24.04

Missing for an ordinary user: `bubblewrap`, `socat`, `ripgrep`, and an AppArmor profile, because
`kernel.apparmor_restrict_unprivileged_userns = 1`. The shortest line:

```sh
sudo sh -c 'apt-get install -y bubblewrap socat ripgrep; printf "abi <abi/4.0>,\ninclude <tunables/global>\nprofile bwrap /usr/bin/bwrap flags=(unconfined) { userns, }\n" > /etc/apparmor.d/bwrap; apparmor_parser -r /etc/apparmor.d/bwrap'
```

The install command does the same, and also turns off `bwrap-userns-restrict` where a newer Ubuntu ships it (that
branch did not run: the runner has no such file). The line above was run as it stands.

- **Carrying the three programs** (5.7 MB unpacked) removes `apt`, not `sudo`: `bwrap: setting up uid map: Permission
  denied`. With a profile for the carried path the canary box started. CurseForge would not allow them in the jar; the
  installer could bring them.
- **From inside a box**, the host being the server's own user:

```text
cannot: ls …/w/run                              (No such file or directory)
cannot: cat …/w/run/config/almighty/token       (No such file or directory)
cannot: sh -c echo x > "…/w/run/x"              (Directory nonexistent)
cannot: kill -0 4688                            (No such process)
CAN:    claude --version -> 2.1.358
processes seen: 4
```

All thirteen of the host's own box checks passed too. **Without** a box this protection is absent, but there minds have no
shell and no files.

## 6. Boxes on macOS

The host's own runner and box rules, unchanged, started a box on both kinds of Mac. From inside (run; the Keychain
held a made-up secret that every program outside could read):

```text
cannot: ls …/srv     cannot: cat …/config/almighty/token     cannot: ls /Users/runner     cannot: ls /tmp/
cannot: sh -c echo x > "…/srv/x"     cannot: kill -0 1430     cannot: ps -axo pid,command (Operation not permitted)
cannot: security find-generic-password -s almighty-spike -w …/login.keychain-db
CAN:    sh -c echo x > "$PWD/x"     CAN: claude --version -> 2.1.358
```

With the Linux gate opened by hand, three faked programs and three system folders added, the host's own check passed on reaching the relay, refusing
other local ports, hiding the secrets and writing the workspace. What stands between us and boxes there:

| Where | What | Size (estimate) |
|---|---|---|
| `box.ts`, `setup.ts`, `main.ts` | Refuse anything but Linux; ask for bubblewrap, socat and ripgrep, which macOS does not need | 20 lines |
| `box-spec.ts` | `/System`, `/private/var/select` and `/private/etc` must be readable, or Node.js inside fails on `openssl.cnf` | 3 lines |
| `box.ts`, the canary | Two checks fail. One sees that a closed folder's entry exists: names asked for directly are visible on macOS, lists and contents are not. The other finds another `TMPDIR`; cause not looked into | 20 lines |
| `box.ts`, memory watch | Reads `/proc`; `ps` gives the same numbers. No files in memory to count there | 50 lines |
| `leftovers.ts` | Reads `/proc`; replaced by the record of started processes (section 1) | 40 lines |

One difference stays: a box on macOS can tell whether a file of a known name exists. A whole session in such a box was not run.

## 7. Updating

```text
before: host-1.0.0-alpha.6  node-22.24.0  servers
after:  host-1.0.0-alpha.7  node-22.24.0  servers      host.toml: max_live = 3 (the owner's edit, kept)
session before 32d901b0-…, the mind's next start resumes 32d901b0-…
```

Each server names the version it uses, and a version goes when no server names it. Two servers on two versions kept
both; a version that cannot be fetched left the old host running; with one server's folder gone its version was removed
(all run, launcher alone):

```text
almighty-host: host 9.9.9 could not be fetched, so 1.0.0-alpha.6 runs on: npm error code E404
almighty-host: host-1.0.0-alpha.7 removed
```

A new Node.js version is not handled by the spike's launcher.

## 8. Signing in

Run in a container, on the runners and with an empty home. One early `claude auth status` on the cloud machine itself, also with an empty home,
found that session's own sign-in. Nothing was printed or used, and the sign-in runs moved off that machine.

| | `claude auth login` | `claude setup-token` |
|---|---|---|
| Without a terminal (run) | Prints the link and `Paste code here if prompted >` | Prints nothing, though it opens the browser |
| Opens the browser by itself (run) | Yes: Edge on Windows; `open` and `xdg-open` are called on macOS and Linux | Yes |
| Code through stdin (run, made-up code) | Read and refused properly: `That code wasn't accepted`, exit 1 | No reaction. In a pseudo-terminal it works the same as login |
| Link on another device | The link carries no local address, and the prompt takes the code. To the end: not tried, needs an account | The same, in a pseudo-terminal |
| Where the credential is (read) | Claude Code keeps it: `~/.claude/.credentials.json`, on macOS the Keychain | Printed once; whoever started it must store it |
| How long (read) | Renewed by Claude Code until an end date `claude auth status --text` shows | One year |
| Default model (read, `docs/reference/gm-host.md`) | Opus | Sonnet |
| Boxes (read, `relay.ts`) | **No**: the relay has no credential to add | Yes |

**Recommended: `claude auth login` alone, for both choices.** `--claudeai` is the subscription and `--console` pays by
API use. Both print a link and wait for a code in the same way (run), so the two are equally easy and nobody pastes a
key. `setup-token` needs a pseudo-terminal, which neither Java nor Node.js has, and would make us read and store the owner's token.

Two things stand in the way:

1. **Boxes.** The relay would have to read Claude Code's own credential and follow its renewal. Not tried.
2. **The rules.** Anthropic's [legal page](https://code.claude.com/docs/en/legal-and-compliance) (read) lets an end user
   sign in "to the unmodified Claude Code binary with their own Claude subscription". It also forbids developers to
   "offer Claude.ai login into their own applications" and to "collect, store, or intermediate Claude.ai credentials".
   Starting the stock command looks allowed. A code typed in the game chat and passed on by the mod, the relay adding
   the owner's token, and one plan answering other players are each doubtful. Ask Anthropic before building on them.

A code typed as a command may also reach the server's log, so the console or a hidden field is better than chat (thought).

## The old reasons against "the mod starts the host"

| Reason | Now |
|---|---|
| Servers often have no Node.js | No longer holds: it comes with the host |
| The host shares the server's user | Holds. In a box a mind reaches neither the server nor the token (run). The host itself can, as it can today when an owner runs the one command in the server's folder |
| The host ends with the server | Holds, and is what an owner expects. Minds resume (run). Background work in a mind ends at each restart |
| Process care moves into the jar | Holds, but it is small: 108 lines, with the stdin rule doing most of it |

A server that runs as a user of its own (systemd, `minecraft`) does not see a host installed for another user. The
installer should compare the folder's owner with its own user and say so, or install into the server's folder.

## Recommendation

Build it, with these changes to what was tested:

1. **Ship one ready archive per system instead of running npm.** On Windows unpacking took 9 to 13 s against 66 to
   107 s, for installs and updates alike. It also fixes every package's version, which `npm install <tgz>` does not. Claude Code itself should still
   come from Anthropic's own package, so that we do not distribute it.
2. **Keep the mod's part as small as here:** find, start, close stdin, start again. Everything that changes stays in the host.
3. **Record started processes in the host's state** and end them at the next start, on every system.
4. **The installer asks for sudo once**, says what for, and goes on without boxes when refused.
5. **One archive for panels, 48 MB**, and a line in the docs about memory.
6. **Turn the bridge on in single player** when a host is installed.
7. **Keep the systemd unit** as the documented way for owners who want the host under another user.

## Only Artem decides

- Whether to ask Anthropic about the sign-in through the game and about one subscription answering other players.
- Whether `bridge.integrated` becomes on by default.
- Whether CurseForge is asked if a mod may start a program that then updates itself. Its policy does not name this case.
- The address of the install command, and its publication.

## Not checked

A real account and a real model; a real panel; a home PC with antivirus; ARM on Linux and Windows; Fabric and Minecraft
26.x with the mod side running; the sudo prompt with a person typing (the runner's sudo asks nothing); other Linux distributions than Ubuntu for boxes.

## Files

`spike/`: `install.sh`, `install.ps1`, `install.mjs`, `launch.mjs`, `src/` (the mod side), `src-client/` (opens and
closes worlds), `drive.py` (the runs of 1, 2, 3, 7), `boxes.mjs` (5, 6), `signin.py` (8), `build.sh`. The runs:
`.github/workflows/one-step-spike.yml`, temporary, on this branch only. CI runs
[Linux](https://github.com/zentixua/almighty/actions/runs/53280377221),
[panels](https://github.com/zentixua/almighty/actions/runs/53280816113),
[small panel archive, Intel Mac](https://github.com/zentixua/almighty/actions/runs/53281237388),
[single player, Apple Mac](https://github.com/zentixua/almighty/actions/runs/53281365057),
[Windows](https://github.com/zentixua/almighty/actions/runs/53281398893). Later commits on this branch hold the runs
for musl, the sudo line, macOS boxes and the Keychain.
