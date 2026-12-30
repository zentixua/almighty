# Notice

Almighty is licensed under the [GNU General Public License, version 3 only](LICENSE). It contains work by others:

## Baritone

`src/main/java/ua/zentix/almighty/engine/` holds the walking core of [Baritone](https://github.com/cabaletta/baritone),
by leijurv, Brady and the Baritone contributors, licensed under the GNU Lesser General Public License, version 3 or any
later version ([LICENSE.LGPL-3.0](LICENSE.LGPL-3.0)).

- Version: branch `26.3`, commit `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` (22.11.2026).
- Changed for Almighty from 22.12.2026 on: 55 of its files with their package renamed, adapted to Minecraft 1.21.1 to
  26.4.1 and to a server's player; the parts for the client, mining, building and caching left out. Each file keeps its
  header and says whether it was changed or written for Almighty.
- [`scripts/sync_baritone.py`](scripts/sync_baritone.py) makes the changed files from that commit, so every change can be
  read there. Almighty's source, this folder included, is at <https://github.com/zentixua/almighty>.

Almighty is not affiliated with or endorsed by the Baritone project.

## QuickJs4J, Endive and QuickJS

The jar carries, unchanged, [QuickJs4J](https://github.com/roastedroot/quickjs4j) 0.2.0 and
[Endive](https://github.com/bytecodealliance/endive) 1.3.0 (Apache License 2.0), and in QuickJs4J the QuickJS engine (MIT
License). They run the game master's programs on players' clients.
