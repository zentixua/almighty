# Update Almighty

English · [Русский](../ru/install/updating.md)

Move a server to a new release of Almighty: the mod, the GM host, the plugin and players' clients.

## Before you update

- Read the release notes on the [releases page](https://github.com/zentixua/almighty/releases), first their "Before you
  update" part. Alphas and betas are marked Pre-release there and are never shown as Latest: take the newest version
  at the top. Until 1.0.0 a release may change a file without migrating it; the notes say what to do.
- Back up the world, `config/almighty/` ([files](../reference/files.md)) and the GM host's `host.toml`.
- From 1.0.0-alpha.6 or older, with the server stopped, move everything except `world/`, `games/` and `rights/` from
  `<world>/almighty/files/` to `config/almighty/files/`, and the same from `<world>/almighty/files.meta/` to
  `config/almighty/files.meta/`: the game master's skills, notes and memory are now read only there, and `files.meta/`
  keeps its private files private. Then delete `<world>/almighty/changes/files/`: it holds old copies of those texts,
  which erasing no longer reaches. Changes to files made before the update are then undone file by file
  ("put back the earlier version"), not by their change. While old files lie in the open world's folder, the server log
  names it at each start and the game master is told that they are not read.
- With several maps, move the files of the map you play most first, then those of each other map. Where both have a file
  at one path (`memory/alex/likes.md`), do not overwrite: give the second one another name with everything that belongs
  to it, or delete it if you do not need it. For `likes.md` that is, in `files/`, `likes.md` and the folder
  `likes.history/`, and in `files.meta/`, `likes.md.json` and the folder `likes.md.history/`: they become
  `likes-map2.md`, `likes-map2.history/`, `likes-map2.md.json` and `likes-map2.md.history/`. The game master can merge the
  two later. What you leave in a map's folder is not read, and erasing does not reach it.
- From 1.0.0-alpha.6 or older, undo what you may still want undone before you update: the first start of the new
  version deletes a world's old undo records, and `undo` then reaches only what is done after it. The world itself, what
  was built and the audit log stay.
- Update the mod and the GM host together: the host must come from the same release as the mod. Stop the host
  first (step 1 below), update the mod, then finish the host. From 1.0.0-alpha.4 or older, move the host once
  ([below](#move-the-gm-host-from-100-alpha4)).

## Update the mod

Stop the server, replace the jar in `mods/` with the new release's `almighty-<version>+<minecraft>-<loader>.jar` for
the same Minecraft version and loader (remove the old jar; two Almighty jars do not load), and start it. Your settings,
policy, agents and world data stay. In single-player, do the same in the game instance's `mods/`.

## Update the GM host

Started with one command: stop it (Ctrl+C) and run the command with the new version, which `/almighty minds` prints. Your
answers and the minds' sessions stay. As a service:

1. Stop the host: `systemctl stop almighty-gm-host`.
2. Install the new package over the old one, in the folder you installed into; `host.toml` and `host.env` stay:

   ```sh
   cd /srv/almighty-gm-host && rm almighty-gm-host-*.tgz
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
   ```

   With a clone, run in `/srv/almighty/mcp/gm/host`: `git checkout -- package-lock.json && git fetch origin tag
   v<version>`, then `git checkout v<version> && rm -rf dist && npm ci && npm run build`.
3. Compare your `host.toml` with the release notes and the [GM host settings](../reference/gm-host.md). A setting
   the host no longer knows does not stop it: at the start it names it, and what holds instead of one a release removed.
4. If the release changed or added systemd units (`almighty-gm-host*.service`, `almighty-gm-host-update.timer`; the
   notes say so), copy them from there to `/etc/systemd/system/` again, check their paths as on
   [the install page](gm-host.md#run-it-as-a-service), and run `systemctl daemon-reload`. To have the host keep its
   Claude Code current, enable the update timer ([Keep Claude Code current](gm-host.md#keep-claude-code-current)).
5. Start the host: `systemctl start almighty-gm-host`. If it does not stay up, `journalctl -u almighty-gm-host -n 20`
   says why. The server hands every unanswered line back to it, and each mind resumes its session; `/almighty minds`
   in the server console says `host connected`.

## Move the GM host from 1.0.0-alpha.4

Up to 1.0.0-alpha.4 the host was an archive unpacked into `/srv/almighty`; now it is an npm package in a folder of its
own. Its unit also had three settings that kept minds from getting [boxes](gm-host.md#boxes). The units' names,
`/etc/almighty` and the state in `/var/lib/almighty-gm-host` stay, so every mind resumes its session. As root, with the
server already on the new mod:

```sh
systemctl stop almighty-gm-host almighty-gm-host-update.timer
mkdir -p /srv/almighty-gm-host && cd /srv/almighty-gm-host
curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
cd /etc/systemd/system
sed -i -e 's#/srv/almighty/mcp/gm/host/dist/#/srv/almighty-gm-host/node_modules/almighty-gm-host/dist/#' \
  -e 's#/srv/almighty/mcp/gm/host#/srv/almighty-gm-host#' almighty-gm-host.service almighty-gm-host-update.service
sed -i -E '/^Protect(KernelTunables|KernelLogs|Hostname)=/d' almighty-gm-host.service
grep -rn '^[^#]*/srv/almighty/' almighty-gm-host*.service* /etc/almighty/host.toml
```

The first `sed` changes only the paths and the second deletes the three settings, so your own edits to the units stay.
The `grep` line should print nothing: what it prints still names the old folder, so first correct or delete it
(`plugin_dir` in `host.toml`: delete it). Then:

```sh
systemctl daemon-reload
systemctl start almighty-gm-host almighty-gm-host-update.timer
sleep 10
journalctl _SYSTEMD_INVOCATION_ID=$(systemctl show -p InvocationID --value almighty-gm-host) -o cat | grep -i box
```

The last line should print `each mind runs in a box of its own`. `NO BOXES` names what is still missing
([Boxes](gm-host.md#boxes)); the game master works meanwhile, without them. Without the update timer, leave its two units
out of these lines.

When `/almighty minds` in the server console says `host connected`, delete the old folder: `rm -r /srv/almighty` (look
first whether you keep anything of your own there). A host you start by hand needs only the new package and its
`host.toml`: its state is outside the old folder too.

## Update the plugin

The GM host carries its own copy of the plugin, updated with the host. For the apps you connect yourself: the Almighty
plugin comes from the repository's marketplace. In Claude Code, run
`claude plugin marketplace update almighty && claude plugin update almighty@almighty`, then restart your sessions.
Other apps: reinstall it the way you installed it
([the plugin](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md)).

## Players' clients

Players who have the jar, for voice or client programs, replace it in their client's `mods/` with the new
release's jar for their Minecraft version and loader. Players without it need nothing.

See also: [Install the GM host](gm-host.md) · [Release notes](../releases/README.md)
