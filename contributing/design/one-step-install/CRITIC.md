# One-step install: an independent critique (2 January 2027)

**Verdict: yes to the idea, not yet to this version.** One command, its own Node.js and a mod that only starts what is
installed are right, and the [spike](https://github.com/zentixua/almighty/pull/1150) shows they work. Findings 1 to 6
must change first; none needs a new part.

Marks: **(run)** tried for this critique; **(read)** in our code, the spike or the named page; **(thought)** reasoning.

## What changes the proposal

1. **Installed "for the user", the host is invisible to many servers:** under systemd as `minecraft`, or in Docker, the home
   folder is another one. Java ignored `HOME=/data` and looked in `/nonexistent` for user `nobody` (run).
   **Change:** in a server's folder install into `<server>/almighty-host`, owned by that folder's owner, the secret included
   and readable only by them. The spike's mod already looks there first. Price: about 530 MB a server.
2. **The rented panel breaks two rules.** The 48 MB archive is only a downloader: started by the mod, it fetches
   215 MB more. CurseForge: programs "must not be downloaded at runtime", a required one "must be downloaded manually by the
   player". And a sign-in code typed in the console passes through the mod. CurseForge: mods must never "access, read, store
   or send credentials"; Anthropic: developers may not "collect, store, or intermediate Claude.ai credentials"
   ([legal page](https://code.claude.com/docs/en/legal-and-compliance)) (all read).
   **Change:** the same command on the owner's own PC, answer "my server is on a rented panel", makes the complete Linux
   folder (Claude Code fetched from Anthropic), with the jar and the key or `claude setup-token` token the owner pasted. They
   upload it by SFTP, since it is over the panels' usual 100 MiB upload limit.
3. **The two ways to pay are not equal, and sudo often buys nothing.** The game master's own workspace (shell, files, web
   pages) needs an API key or a `setup-token` token. The browser sign-in gives none, and neither does a server run as root,
   common on a VPS (read: host README).
   **Change:** ask for sudo only where it helps: Linux, not root, key or token. Say the difference in the question.
4. **The 5 dollar cap is wrong for a subscription and silent for a key.** The host counts list prices whoever pays (read),
   so a subscriber is stopped by a "budget" nobody charged. With a key it allows 120 dollars a day.
   **Change:** subscription: no dollar cap, "it shares your Claude limits". Key: keep 5 and print "at most $5 an hour, up to
   $120 a day; change it here". Still no question.
5. **With `online-mode=false` the defaults are untrue.** Without a login mod nobody is verified: friends cannot build, the
   named owner has no rights (read: `Identity.java`). Trusting names lets anyone who joins as the owner run scripts.
   **Change:** for "friends" the installer then sets `identity = "offline"`, writes no owner and says "the owner acts from
   the console; for owner rights in game add MixAuth (NeoForge)". For "anyone" all stay guests. These settings exist.
6. **In the wrong folder, or on Paper, it says "Done".** The spike installs only the host and says "start the server"
   (read: `install.mjs`). It will be a common mistake (thought).
   **Change:** no server here: offer the folders of running servers, else ask where it is. Paper, Spigot, Forge or a
   version without a jar: say what is needed, install nothing.
7. **A second server on the machine gets no game master,** nor does a single-player world beside a home server: both want
   port 25650, and the second only logs an error (read: `BridgeStart.java`).
   **Change:** if the port is taken and was not set by hand, use the next free one.
8. **Updating by the same command has two traps.** Windows will not replace the jar of a running server. In a packwiz
   modpack the pack puts its own jar back beside ours (both thought), and two Almighty jars do not load (read).
   **Change:** server running: "stop it, then press Enter". `packwiz.json` in the folder: leave the jar, install the host.
9. **The host's update must be its own act.** In the spike the mod starts a launcher and names the version to fetch, close to
   the rule in 2.
   **Change:** the mod starts the installed host; the host asks the mod's version, updates and restarts itself. The store
   page says so. This is my reading of the policy, no promise of a reviewer's.
10. **On a small server the system may kill Minecraft for the game master's memory,** as it usually ends the biggest program.
    **Change:** the host marks itself to go first (`oom_score_adj = 1000`; setting it needs no rights, run; not tried at a
    real limit).
11. **A window saying "paste this into a terminal" looks like a known scam,** and most players do not know where to paste.
    **Change:** it says what the program is, its size and that Claude is paid; one button opens our page with the command, a
    copy button and how to open a terminal.

Smaller, but plainly wrong:

- `irm … | iex` fails in the old Windows command prompt. uv's form works in both:
  `powershell -ExecutionPolicy ByPass -c "irm … | iex"`. It takes no arguments, so agents on Windows need a second form.
- Under `curl | bash` a plain question takes the script's next line as its answer (run): ask through `/dev/tty`.
- GitHub's "latest release" skips our alphas (run): the script must carry its version.
- npm makes a Windows install 72 to 115 s, one archive 9 to 13 s (read): ship our packages as one, Claude Code apart.

No trouble found with a launcher's Java or `screen`. Antivirus on a home PC is untested: try one before release.

## What can go

- **"Who owns it",** when `ops.json` has exactly one level 4 operator: show the name. **"Who plays",** when the whitelist is
  on: friends.
- **The console sign-in, the small panel archive,** and **sudo** for most people.

## What the best installers do that this does not

Read today: [Claude Code](https://code.claude.com/docs/en/setup),
[uv](https://docs.astral.sh/uv/getting-started/installation/), [OpenClaw](https://docs.openclaw.ai/install).

- **A way to see that it works** (`doctor`, a status command). Ours: check the payment at the end, then "start the server,
  write `/gm hello`"; the console says "game master connected" or why not.
- **A documented way to remove it.** Ours: the same command with `--remove`.

## The corrected proposal

- Two parts; one command per system; its own Node.js; nothing needed beforehand.
- **Server's folder:** all goes into it, for the user the server runs as. **Player's PC:** into the home folder. **Rented
  panel:** the command on the owner's PC makes a folder to upload by SFTP.
- **It asks how to pay;** who plays and who owns only when the server's files do not say. Arguments replace questions.
- **Subscription:** everything in the game, no dollar cap. **Key:** 5 dollars an hour, and the workspace on Linux after one sudo.
- **The mod** starts and stops the host, finds a free port, downloads nothing, never sees a secret. Without a host: a window
  with one button, or one console line.
- **Updating:** launcher or modpack, else the same command with the server stopped. The host follows by itself.
- **Defaults** as proposed; without account checks friends build and the owner acts from the console.

## Only Artem decides

Whether to recommend a subscription where **other people** play. Anthropic allows signing in to stock Claude Code with one's
own plan, but plan limits "assume ordinary, individual usage" (read). Alone it is clear. For a public server I would offer
both and name the key first.
