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
- A mind's box may reach the web by default (row `web`, member). So a mind can already put a text on a public site.

## The options

| | Player sees | Owner does | Who can read it, how it ends | Cost |
|---|---|---|---|---|
| **A. Nothing new**: chat, written book, dialog | Text inside the game. No layout, nothing to open outside or send to a friend. Dialogs only on 26.x, and only the owner's by default (`speak.clicks`) | Nothing | Whoever got it; a book is an item and stays | One line in a note |
| **B. The bridge serves a file** | A web page, over HTTPS if the owner set that up | Puts the bridge on the internet: it listens on loopback by default | Whoever has the link; until it is ended | As C, and an exposed bridge |
| **C. The game port serves a file** | A web page at the address they joined with, over plain HTTP | Nothing on a dedicated server players reach directly | Whoever has the link; until it is ended or runs out | One method, one rights row, one chat tag, a second path in `PackHost` |
| **D. A port of its own** | As C | Opens and forwards another port; shared hosts limit which are available | As C | A second server and its settings |
| **E. A public paste, or a service of ours** | An HTTPS page or raw text on somebody's site | Nothing, or trusts the service | Whoever has the link; ends when the site says | A dependency on a third party, or a service we run for good |

**How others do it.** [BlueMap](https://github.com/BlueMap-Minecraft/BlueMap/blob/master/common/src/main/resources/de/bluecolored/bluemap/config/webserver.conf)
(port 8100) and [Dynmap](https://github.com/webbukkit/dynmap/wiki/Configuration.txt) (8123) do D; Dynmap calls the port
"the most common cause for a web map not to work". The
[LuckPerms editor](https://luckperms.net/wiki/Web-Editor-Technical-Details) and
[spark](https://spark.lucko.me/docs/misc/Raw-spark-data) do E, through their author's own
[bytebin](https://github.com/lucko/bytebin) services.
[Polymer AutoHost](https://polymer.pb4.eu/latest/user/resource-pack-hosting/) does C for resource packs, and so does
Almighty ([resource-pack-hosting.md](resource-pack-hosting.md)).

## Recommendation: C

A page is a public copy of its own, not a file whose access is widened.

- **Publishing.** The GM writes `pages/<name>.html` or `.txt` with the `file` tool. Like `packs/<name>` today
  (`Tools.fileLever`), the path leads to a method of its own, so the gate asks a new row, `pages`, at every write. Only
  the page's requester, the owner or an admin may rewrite or end it. `read` and `list` show the live pages: for whom,
  until when, how often opened. The file tree must learn to refuse `pages/`, or a rule could write there past the gate.
- **The link** holds only a random 128-bit key. A rewrite keeps it, so a shared link stays good.
- **Serving.** `GET|HEAD /page/<key>` beside `/pack/…`, with the same limits on head size, deadline and stalled reads,
  and a download cap of its own, so readers of pages cannot starve a required pack. Live pages are few (32, and a few
  per person) and small (64,000 characters), so they are served from memory: no disk, no lock on the network threads.
- **The address** is each reader's own: the host they typed when they joined, as for a pack push. A chat tag,
  `<page:name>`, shows a label and carries that address. `say` renders once per language today
  (`Markup.Line.forPlayer`) and must do so per address too. For a reader without a known address, or offline, there is
  no link, and the result of `say` tells the GM.
- **Ending.** An empty write, `undo` of any call that wrote the page, or seven days after the last write. The key and
  the text are then deleted. Both stay out of the journal and the export, so nothing revives a dead link.

### Security

- **What a hostile player could make it serve:** text they talked the GM into, at the server's address. Never a file
  off the disk, and never in place of somebody else's page.
- **A false address:** a changed client can claim any host. With one address for all, the GM would post an attacker's
  link as its own; with an address per reader, that client misleads only itself.
- **In the browser** a page can do nothing active. The header `Content-Security-Policy: sandbox; default-src 'none';
  style-src 'unsafe-inline'; img-src data:` leaves text, styles and inline pictures. Tried in Chromium 159 against a
  small stand-in server: a script did not run, a form did not send, an outside picture did not load; a plain link
  worked. A page can still lie and link, as chat can.
- **Who can read it:** whoever has the link, and whoever watches the network, since it is plain HTTP. The tool's text
  must say that a page is public.
- **What code cannot hold:** a mind that may read a secret can write it into a page, as it can into chat.

### Rejected

- **The web folder of an installed map mod:** a special case for each mod.
- **The bridge (B)** carries operator rights and is on loopback for that reason. An owner who already gave it a public
  HTTPS address would get better links, but that is a second way to do one thing, for a minority.
- **A reader name in a file's metadata** ("whoever has the link") looks smaller. But any later writer would change the
  page without asking the row, undo or import would revive a dead link, and a set readers list shuts other minds out.

## What speaks against it

- **The browser warns.** Since version 154 (October 2026) Chrome [asks before the first
  visit](https://blog.google/security/https-by-defau/) to a public site without HTTPS. We cannot fix that: a
  certificate needs a name the owner controls.
- **It does not work everywhere,** and the server cannot always tell. Behind a proxy or a Minecraft-only tunnel the
  link is often dead though the address looks right; the count of openings is the only sign. It is off in single player
  and with `packs.host = false`. `packs.public_url` does not help: it names a folder of packs.
- **The link shows the server's address** to anyone it is passed to.
- **One request so far.** If a book would have satisfied that player, A is enough.

**Cost** (an estimate): 300 to 400 lines and their tests, docs in both languages, no new dependency. The line about
books in the GM's notes can go in at once.

## The question for the owner

**May the server publish pages at your address without you switching it on?** Issue #811 asks for off by default.
Proposed instead: on, at a member's request, because the same request may already reach the web through the mind's box
(`web`, member) and end on a public paste. Against: this text is served by your machine, under your address. If the
answer is no, the row starts at owner, and lowering it is the switch. Closing the row later stops new pages; live ones
run out.
