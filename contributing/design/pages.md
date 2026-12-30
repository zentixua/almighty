# Pages a player can open (proposal, 2026-12-30)

Question (#811): a player asked for a page with a link, and the game master (GM) had nowhere to put it. File hosts
refused it, and it ended on a public paste after 9.5 minutes. What should Almighty offer? Nothing here is built.

**Answer: publish a page as a separate, public copy, served by the HTTP host that already answers on the game port for
resource packs. Not by the bridge.** For text meant to be read in the game, a written book already works, and the GM's
notes should say so.

## What was checked

- No address serves a file of the GM today. The bridge has `/rpc`, `/mcp` and sign-in; `packs/PackHost` answers only
  `/pack/<sha1>.zip` on the game port.
- A book is possible today: `written_book_content` is a plain component (`ContentLimits.PLAIN_COMPONENTS`), and web
  links pass in books and chat (`ComponentCheck.SAFE_CLICKS`). Giving one needs the right to give items (`self.items`,
  `others.give`). No note of the GM mentions it.
- A mind's box may reach the web by default (row `web`, member). That is how the page got to the paste.

## The options

| | Player sees | Owner does | Who can read it, how it ends | Cost |
|---|---|---|---|---|
| **A. Nothing new**: chat, written book, dialog | Text inside the game. No layout, nothing to open outside or send to a friend. Dialogs only on 26.x, and only the owner's by default (`speak.clicks`) | Nothing | Whoever got it; a book is an item and stays | One line in a note |
| **B. The bridge serves a file** | A web page, over HTTPS if the owner set that up | Puts the bridge on the internet: it listens on loopback by default | Whoever has the link; until it is ended | As C, and an exposed bridge |
| **C. The game port serves a file** | A web page at the address they joined with, over plain HTTP | Nothing on a dedicated server players reach directly | Whoever has the link; until it is ended or runs out | One method, one rights row, one chat tag, a second path in `PackHost` |
| **D. A port of its own** | As C | Opens and forwards another port; many hosts give none | As C | A second server and its settings |
| **E. A public paste, or a service of ours** | An HTTPS page or raw text on somebody's site | Nothing, or trusts the service | Whoever has the link; ends when the site says | A dependency on a third party, or a service we run for good |
| **F. The web folder of an installed map mod** | A page beside the map | Installs that mod | Everyone who finds it | A special case for each mod |

## How others do it

- **An own port:** [BlueMap](https://github.com/BlueMap-Minecraft/BlueMap/blob/master/common/src/main/resources/de/bluecolored/bluemap/config/webserver.conf)
  (8100) and [Dynmap](https://github.com/webbukkit/dynmap/wiki/Configuration.txt) (8123) run a web server inside the
  game server. Dynmap's docs call the port "the most common cause for a web map not to work".
- **A central service:** the [LuckPerms editor](https://luckperms.net/wiki/Web-Editor-Technical-Details) and
  [spark](https://spark.lucko.me/docs/misc/Raw-spark-data) upload data to instances of
  [bytebin](https://github.com/lucko/bytebin) that their author runs, and link to a viewer on their own site. Those
  instances serve those tools; they are not a host for our pages.
- **The game port:** [Polymer AutoHost](https://polymer.pb4.eu/latest/user/resource-pack-hosting/) serves resource packs
  on it and asks for an address only behind a proxy. Almighty does the same, without a mixin
  ([resource-pack-hosting.md](resource-pack-hosting.md)).

## Recommendation: C

A page works like a resource pack: a thing of its own that is published, not a file whose access is widened.

- **Publishing.** The GM writes `pages/<name>.html` (or `.txt`) with the `file` tool. As `packs/<name>` does today
  (`Tools.fileLever`), the path leads to a method of its own, so the gate asks a new row, `pages`, at every write.
  The file tree refuses the path, so a rule cannot write a page past the gate. `list` shows the live pages, for whom each
  was made, when it ends and how often it was opened.
- **The key** is random, 128 bits, and is all the link holds. A rewrite keeps it while the page lives.
- **Serving.** `GET|HEAD /page/<key>` beside `/pack/…`, with the same limits on head size, deadline and stalled reads,
  but a download cap of its own, so readers of pages cannot starve a required pack. Live pages are few (32, as packs) and
  small (64,000 characters), so their bytes stay in memory: a request reads no disk and waits for no lock.
- **The address** differs per reader. `PackHost` records the host each player typed, and a pack is pushed to each player
  at their own. A chat tag, `<page:name>`, does the same: everyone gets the link at the address they joined with.
- **Ending.** An empty write, `undo` of the publishing call, or seven days after the last write. The key is then
  destroyed. No undo or import brings it back (pages stay out of `Portable`); publishing again makes a new link.
  The requester, the owner and an admin may end a page.

### Security

- **What a hostile player could make it serve:** text they talked the GM into, at the server's address. Never a file off
  the disk: a request names a key, and only a write to `pages/` makes one.
- **A false address.** A changed client can claim to have joined at any host. With one address for all, the GM would post
  an attacker's link to everyone as its own. With an address per reader, that client only misleads itself. The GM never
  gets an address as text.
- **What the page can do in a browser:** nothing active. The header
  `Content-Security-Policy: sandbox; default-src 'none'; style-src 'unsafe-inline'; img-src data:` leaves text, styles and
  inline pictures. Tried in Chromium 159 against a small stand-in server: a script did not run, a form did not send, an
  outside picture did not load; a plain link still worked. So a false login form collects nothing, but a page can still
  lie and link, as chat can. `nosniff`, `no-store`, `no-referrer` and `noindex` go with it.
- **Who can read it:** whoever has the link, and whoever watches the network on the way, since it is plain HTTP. A page is
  public; the tool's text must say so. A copy somebody saved stays.
- **What code cannot hold:** a mind that may read a secret can write it into a page, as it can into chat. The row limits
  who may ask, not what the text says.

### Why not the bridge

The bridge carries operator rights and is on loopback for that reason. Opening it so that players can read a page is a
bad trade, and few owners would. An owner who has already given it a public HTTPS address would get better links from B,
but that is a second way to do one thing, for a minority.

## What speaks against it

- **The browser warns.** Since version 154 (October 2026) Chrome
  [asks before the first visit](https://blog.google/security/https-by-defau/) to a public site without HTTPS. The same
  holds for a map on plain HTTP, but it is a poor first impression. We cannot fix it: a certificate needs a name the owner
  controls.
- **It does not work everywhere,** and the server cannot always tell. Behind a proxy or a Minecraft-only tunnel the link
  is often dead although the address looks right. The count of openings is the only sign; the GM then offers a book. It is
  off in single player and with `packs.host = false`. `packs.public_url` does not help: it names a folder of packs.
- **The link shows the server's address** to anyone it is passed to.
- **One request so far.** If a book would have satisfied that player, A alone is enough. The gap is real, though: nothing
  the GM has today makes a page outside the game without a third party.

**Cost** (an estimate): 300 to 400 lines for the method, the row, the tag, the store and the second path; tests for the
headers, a dead key, each way to end a page, the row at every write and an address per reader; docs in both languages. No
new dependency. The line about books in the GM's notes can go in at once.

**Rejected:** a reader name in a file's metadata ("whoever has the link"). It looks smaller, but a later write by anyone
who may write the file would change the page without asking the row; undo, import or a new file at that path would revive
a dead link; and a set readers list shuts the other minds out of the file.

## The question for the owner

**May the server publish pages at your address without you switching it on?** Issue #811 asks for off by default. Proposed
instead: on, at a member's request, because the same request may already reach the web through the mind's box (`web`,
member) and end on a public paste. Against: this text is served by your machine, under your address. If the answer is
no, the row starts at owner, and lowering it is the switch.
