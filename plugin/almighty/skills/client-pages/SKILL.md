---
name: client-pages
description: "Interfaces on players' own clients in Almighty as web pages - the part page of a client program, HTML and CSS with Preact, htm and Chart.js as a window, in the HUD or standing in the world, with item slots, drag and drop and live data."
---

<!-- The same text as the file notes/almighty/client_pages.md on the server. Generated: scripts/export_skills.py. -->

# Interfaces as web pages

A client program (skill `client_programs`) draws with `page`: ordinary HTML and CSS, Preact and its hooks, `html` from htm.
All of it is there as globals; there is nothing to import.

    file {action: "write", path: "client/shop", text: {players: "all", data: {gold: 120, goods: [{id: "minecraft:bread", price: 4}]}, code: `
    page.style('.shop { width: 300px; margin: 60px auto; padding: 12px; background: #1d2129; color: #eee } .row { display: flex; align-items: center; gap: 8px }');
    function Shop() {
      const { gold, goods } = useData();
      return html\`<div class="shop"><b>\${gold} gold</b>\${goods.map((g) => html\`<div class="row"><\${Slot} item=\${g.id} />
        <button disabled=\${gold < g.price} onClick=\${() => emit({ buy: g.id })}>\${g.price} g</button></div>\`)}</div>\`;
    }
    render(html\`<\${Shop} />\`, document.body);
    on('key:F8', () => page.window());`}}

- **Where:** `page.window()` takes the mouse and the keys; Esc closes it (`on('close', fn)`). `page.hud()` lies over the game.
  `page.world({at: [x, y, z], yaw, width: 320, height: 200, scale: 0.01})` stands in the world, before anything is rendered or a picture or canvas made (else on `page.create()`):
  `yaw` 0 faces south, `scale` is blocks a pixel, a click with the crosshair works. `page.hide()` takes the page away.
  On 26.x, and with a shader pack on 1.21.1, a page in the world clips nothing at its edges or round corners; under the shader pack what has `opacity` is not there at all. Do without both there.
  More pages beside it, 64 in all (one takes about 0.1 ms of each frame): `const board = page.create(); render(html`…`, board.body); board.hud()`, with the same words, `style` too.
- **Live data:** `useData()` gives `data` and draws again when you write new `data`. No code is sent again.
- **Items:** `<item count="3">minecraft:diamond</item>`, written as for `/give`. `Slot` is the game's slot with its tooltip:
  `item`, `count`, `drag` (what it carries: any value) and `onDrop` (gets it), so moving goods needs no more than these two.
- **Mobs:** `<model type="bakedmodel" yaw="30">minecraft:zombie</model>`. **Charts:** `new (page.chart())(canvas, {...})`, with
  `responsive: false` and a `width` and `height` on the canvas. Keep a chart under 200 points: more take seconds to appear, and
  thousands end the program.
- **Pictures** are files of yours, `src="media/map.jpg"` or `url(media/map.jpg)` (skill `client_programs`), or lie in resource
  packs (`minecraft:textures/item/apple.png`). A page reads no web address itself. PNG, JPEG, WebP, GIF, BMP and SVG; no AVIF, no HEIC. An `<img>` is as
  large as in a browser: by CSS, else its `width` and `height`, else as its picture. A phone's photo stands
  as it was taken; one in print colours (CMYK) may be refused. To play a sheet of frames change only `backgroundPosition`.
- **Sound** is played by the game, at the player's master volume: `<audio src="media/theme.ogg" loop autoplay>` (`controls` for buttons), `new Audio('media/hit.mp3').play()`
  with `volume`, `loop`, `currentTime`, `playbackRate` (0.5 to 2), `ended`; no page has to be shown for it. Ogg Vorbis, MP3, WAV, by `media/` or a pack's name
  (`minecraft:sounds/note/harp.ogg`). Tones and sounds you compute: `new AudioContext()` with oscillators, gains, buffers, `decodeAudioData`; gains to the
  destination, no filters, panners or analysers. 32 sounds at once; of those over 10 s about seven, for the game's music takes its place among eight. All files kept: 32 MB, read again when they were more; what `decodeAudioData` unpacks: 64 MB.
- **What a browser's page has and this one too:** forms with `FormData`, `submit`, `select`, `range`, `date`; pointer events with `setPointerCapture`; `el.animate`, transitions,
  `@keyframes`; grid, sticky, `calc()` and `clamp()`; every kind of gradient; inline SVG shapes; `<dialog>`, `<details>`, `<progress>`; selectors with `:is`, `:has`, `:not`;
  `fetch('media/…')`, `Blob`, `matchMedia`, `structuredClone`. `sessionStorage` lasts as long as the program; `localStorage` reads as empty and refuses to write: `emit` what is to last.
- **Not there, do not try:** list markers and CSS counters (write the dot or number yourself), `columns`, `writing-mode`, `-webkit-line-clamp`, `oklch()`, `color-mix()`; in SVG gradients and
  `<use>`; `iframe`, `<video>`, WebGL, WebSocket, Worker, `XMLHttpRequest`, `alert`, `location`, the clipboard; colour emoji.
- **Size:** the page covers the screen and is at least 640 by 480 pixels, more on most. In a window `body` is as high as it and its
  background fills it; in the HUD and in the world `body` is as high as what is in it.
- **Is it seen?** Read the answer: `not_shown` says which player sees nothing of the page or lacks a picture, and why, `hidden` who has it hidden until the
  program shows it. A window that shows nothing for 2 s is closed, so that the player is not stuck.
- **Cost:** `opacity` and CSS filters draw the whole screen once more: use a paler colour (at most 6 such elements deep and 64 in
  all). Nest flex boxes at most about ten deep. A page that holds the game over a second ends, with the reason in `ended`.
- **Limits,** past which the program ends and says which: 5000 elements, 100 deep; 8 million letters of attributes and texts
  together (a `data:` picture in a hundred rows counts a hundred times: name a file instead). Canvases: 3840 by 2160 pixels
  together; a path of about 3 million divided by the canvas's height lines (half with a shadow); 256 lines of clips; 200 letters in one text; a
  `filter` of one function on a canvas of 1920 by 1080, of more on a smaller one. A picture may have 8 million pixels, a page's 16 million together: past that it is not shown.
- **A canvas is the web's,** in the page or beside it (`new OffscreenCanvas(w, h)`, `document.createElement('canvas')`, `new Image()`): `getImageData`,
  `putImageData`, `toDataURL`, `toBlob` (PNG, JPEG), `filter`, `createPattern`, `Path2D`, `isPointInPath`, `createImageBitmap`, `Blob`, `URL.createObjectURL`.
  A drawing the player made as bytes: `await (await canvas.convertToBlob()).bytes()`. Pixels cross at about a million bytes a second and a turn has
  two: read the part you need, at most 3 million at once. Of canvases beside the page the 64 used last are kept, and as many as fit under the limit above;
  one that leaves the page keeps its drawing, unless it leaves with hundreds of other elements. All patterns together: 2048 by 2048 pixels.
