# Pages a player can open (proposal, 2026-12-30)

Question (#811): a player asked for a page with a link, and the game master (GM) had nowhere to put it. File hosts
refused it, and it ended on a public paste after 9.5 minutes. What should Almighty offer? Nothing here is built.

**Answer: let a file of the GM be read by whoever has its link, served by the HTTP host that already answers on the game
port for resource packs. Not by the bridge.** For text meant to be read in the game, a written book already works, and
the GM's notes should say so.

## What was checked

- No address serves a file of the GM today. The bridge has `/rpc`, `/mcp` and sign-in; `packs/PackHost` answers only
  `/pack/<sha1>.zip` on the game port.
- A book is possible today: `written_book_content` is a plain component (`ContentLimits.PLAIN_COMPONENTS`), and web
  links pass in books and chat (`ComponentCheck.SAFE_CLICKS`). No note of the GM mentions it.
- A mind's box may reach the web by default (row `web`, member). That is how the page got to the paste.

## The options

| | Player sees | Owner does | Who can read it, how it ends | Cost |
|---|---|---|---|---|
| **A. Nothing new**: chat, written book, dialog | Text inside the game. No layout, nothing to open outside or send to a friend. Dialogs only on 26.x, and only the owner's by default (`speak.clicks`) | Nothing | Whoever got it; a book is an item and stays | One line in a note |
| **B. The bridge serves a file** | A web page, over HTTPS if the owner set that up | Puts the bridge on the internet: it listens on loopback by default | Whoever has the link; ends with the file | As C, and an exposed bridge |
| **C. The game port serves a file** | A web page at the address they joined with, over plain HTTP | Nothing on a dedicated server players reach directly | Whoever has the link; ends with the file | A second path in `PackHost`, one reader name, one rights row |
| **D. A port of its own** | As C | Opens and forwards another port; many hosts give none | As C | A second server and its settings |
| **E. A public paste, or a service of ours** | An HTTPS page or raw text on somebody's site | Nothing, or trusts the service | Whoever has the link; ends when the site says | A dependency on a third party, or a service we run for good |
| **F. The web folder of an installed map mod** | A page beside the map | Installs that mod | Everyone who finds it | A special case for each mod |

## How others do it

- **An own port:** [BlueMap](https://github.com/BlueMap-Minecraft/BlueMap/blob/master/common/src/main/resources/de/bluecolored/bluemap/config/webserver.conf)
  (8100) and [Dynmap](https://github.com/webbukkit/dynmap/wiki/Configuration.txt) (8123) run a web server inside the
  game server. Dynmap's docs call the port "the most common cause for a web map not to work".
- **A central service:** the [LuckPerms editor](https://luckperms.net/wiki/Web-Editor-Technical-Details) and
  [spark](https://spark.lucko.me/docs/misc/Raw-spark-data) upload data to instances of
  [bytebin](https://github.com/lucko/bytebin) that their author runs, and link to a viewer on their own site. The random
  key in the link is what finds the data. Those instances serve those tools; they are not a host for our pages.
- **The game port:** [Polymer AutoHost](https://polymer.pb4.eu/latest/user/resource-pack-hosting/) serves resource packs
  on it and asks for an address only behind a proxy. Almighty does the same, without a mixin
  ([resource-pack-hosting.md](resource-pack-hosting.md)).

## Recommendation: C

It reuses two mechanisms and adds no tool, method or setting.

- **Publishing is a reader.** `file` already says who may read a file: names, `all`, `owner`. One more name,
  `web:link`, means "whoever has the link" (the colon keeps it apart from a player's name; it matches no caller of the
  bridge). The server makes a random 128-bit key, keeps it in the file's metadata, and `file` answers with `url` to those
  who may read the file. Taking the name off drops the key; giving it again makes a new one, so an old link stays dead.
- **Serving.** `GET|HEAD /page/<key>` beside `/pack/…`, with its limits: head size, deadline, stall, downloads per
  address. A key is looked up in memory; a request never names a path. `.html` goes out as HTML, everything else as plain
  text. Any other path is still handed on.
- **The address** is the one the asking player joined with (`PackHost`'s handshake record). With no such player, or behind
  a proxy, there is no `url`, only the reason, and the GM makes a book.
- **Ending it:** a writer takes the name off or empties the file; `undo {change}` of the publishing call, as long as
  nothing changed the file since; purge by the owner or the file's subject. `file undo` steps the text back and keeps
  the readers, so it does not end a page.

### Security

- **What a hostile player could make it serve:** text they talked the GM into, at the server's address. Never a file off
  the disk, an owner's table or a grant: those take no readers. A new row, `pages`, decides on whose request a file may
  get the name, read from the server's table like every right.
- **What the page can do in a browser:** nothing active. The header
  `Content-Security-Policy: sandbox; default-src 'none'; style-src 'unsafe-inline'; img-src data:` leaves text, styles and
  inline pictures. Tried in Chromium 159 against a small stand-in server: a script did not run, a form did not send, an
  outside picture did not load; a plain link still worked. So a false login form collects nothing, but a page can still
  lie and link, as chat can. `nosniff`, `no-store`, `no-referrer` and `noindex` go with it.
- **Who can read it:** whoever has the link, and whoever watches the network on the way, since it is plain HTTP. A page is
  public; the tool's text must say so.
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
- **It does not work everywhere:** not behind Velocity, BungeeCord or a Minecraft-only tunnel, not in single player, not
  with `packs.host = false`. `packs.public_url` does not help, since it names a folder of packs. A player on the
  server's own network gets a link with a private address that is no use to friends outside.
- **The link shows the server's address** to anyone it is passed to.
- **One request so far.** If a book would have satisfied that player, A alone is enough. The gap is real, though: nothing
  the GM has today makes a page outside the game without a third party.
- **Small pages only:** a file holds 64,000 characters, pictures included.

**Cost** (an estimate): about 150 lines in `PackHost`, `FileTree`, `FileAccess` and the gate; tests for the headers, a
dead key, each way to end a page and the row; docs in both languages. No new dependency. `FileTree` is being changed by
others now, so this comes after them. The line about books in the GM's notes can go in at once.

## The question for the owner

**May a member's request put a page on the internet at your server's address, or only an admin's?** Proposed: member,
because the same person's request may already reach the web through the mind's box (`web`, member) and end on a public
paste. Against: this text is served by your machine, under your address.
