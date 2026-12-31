# Notice

Almighty is licensed under the [GNU General Public License, version 3 only](LICENSE). It contains work by others:

## Baritone

`src/main/java/ua/zentix/almighty/engine/` holds the walking core of [Baritone](https://github.com/cabaletta/baritone),
by leijurv, Brady and the Baritone contributors, licensed under the GNU Lesser General Public License, version 3 or any
later version ([LICENSE.LGPL-3.0](LICENSE.LGPL-3.0)).

- Version: branch `26.3`, commit `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` (22.11.2026).
- Changed for Almighty from 22.12.2026 on: 48 of its files with their package renamed, adapted to Minecraft 1.21.1 to
  26.4.1 and to a server's player; the parts for the client, mining, building and caching left out. Each file keeps its
  header and says whether it was changed or written for Almighty.
- [`scripts/sync_baritone.py`](scripts/sync_baritone.py) makes the changed files from that commit, so every change can be
  read there. Almighty's source, this folder included, is at <https://github.com/zentixua/almighty>.

Almighty is not affiliated with or endorsed by the Baritone project.

## QuickJs4J, Endive and QuickJS

The jar carries, unchanged, [QuickJs4J](https://github.com/roastedroot/quickjs4j) 0.2.0 and
[Endive](https://github.com/bytecodealliance/endive) 1.3.0 (Apache License 2.0), and in QuickJs4J the QuickJS engine (MIT
License). They run the game master's programs on players' clients.

## JLayer

The jar carries, unchanged, [JLayer](https://github.com/pdudits/soundlibs) 1.0.1.4 by JavaZOOM (GNU Lesser General Public
License 2.1 or later, [LICENSE.LGPL-2.1](LICENSE.LGPL-2.1)): the reader of MP3 for the pages of client programs. It is a
jar of its own inside the mod's jar, so another version can take its place.

## webp

The jar carries, unchanged, [webp](https://github.com/Glavo/jwebp) 0.2.0 by Glavo (Apache License 2.0): the reader of WebP
for the pages of client programs.

## ApricityUI

`web/` holds the web engine of [ApricityUI](https://github.com/Tower-of-Sighs/AUI), by Tower of Sighs, licensed under the
GNU Lesser General Public License, version 2.1 ([LICENSE.LGPL-2.1](LICENSE.LGPL-2.1)). It draws the pages of client
programs.

- Version: branch `snow`, commit `dc84ad0f444d7b9cde682037f4bdef70d56b260b` (28.12.2026), after its version 1.3.3-fix.1.
- Changed for Almighty on 30.12.2026: package renamed; its browser, network, file, sound, script, container and developer
  parts left out; limits on layout time and picture size added; each file says whether it was changed or written for Almighty.
- [`scripts/sync_apricity.py`](scripts/sync_apricity.py) makes the changed files from that commit, so every change can be
  read there.

Almighty is not affiliated with or endorsed by the ApricityUI project.

## Libraries of client pages

`src/main/resources/almighty/page/` is built from `web/js/` with these inside, unchanged:

- [Preact](https://preactjs.com) 11.3.0, Copyright (c) 2015-present Jason Miller, MIT.
- [htm](https://github.com/developit/htm) 3.1.1, Copyright 2018 Google Inc., Apache-2.0.
- [Remote DOM](https://github.com/Shopify/remote-dom) 1.12.1 and its polyfill 1.7.0, Copyright 2020-present, Shopify Inc., MIT.
- [Chart.js](https://www.chartjs.org) 4.6.4, Copyright (c) 2014-2024 Chart.js Contributors, and its colour library
  `@kurkle/color`, Copyright (c) 2018-2024 Jukka Kurkela, MIT.

The MIT License: Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom
the Software is furnished to do so, subject to the following conditions: The above copyright notice and this permission notice
shall be included in all copies or substantial portions of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF
ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE
AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
OTHER DEALINGS IN THE SOFTWARE.

htm is under the [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0).
