---
name: client-examples
description: "Choosing between a program on a player's client and what every client can do, and eight worked examples - tune settings and measure, find the lagging mod, a personal panel, a shop with a server rule, a cutscene, a mod's setting, a board in the world, a small game. Read client_programs first for how programs are sent, answered and ended."
---

<!-- Generated from src/main/resources/data/almighty/almighty/notes/client_examples.md by scripts/export_skills.py; edit the note, not this file. -->

# Client programs: choosing, and eight examples

How a program is written, answered and ended: `client_programs`. How to measure: `diagnose`. For players without the client part:
`every_client`. Interfaces: `client_pages`.

## A program or vanilla?
1. Everybody must see it, or somebody has no client part: vanilla, for all alike. One look for all beats two half-made ones.
2. It must be there while you sleep and it is a line, a bar or a sound: vanilla with a rule.
3. It needs a layout, typing with live answers, a window that changes while open, the mouse, any key, motion at the frame rate, or the
   player's own settings, frame rate or mods: a program.
4. Some of both: the program for those who have it, and for the `without` of its answer the vanilla row of `every_client`'s table.

What counts (money, items, score that matters, who may do it) is decided on the server by a rule in every case.

Each `js` below is the `code` of `file {action: "write", path: "client/<name>", text: {players: ["Alex"], code, data}}`. The running game is `game`:
`game.mc` is the client itself, `game('<class name>')` any class of the game or a mod, `game.look(object)` what it has, `game.settings('part')` the names of
settings and `game.setting(name[, value])` one of them. What it refuses is closed on purpose: say so, do not go round it.

## 1. Tune a setting and measure
The three numbers are frames a second with the player's value, with 3, and with theirs again: when the first and the last differ much, the scene
changed and the middle says nothing. Read them after half a minute with `events` on `client/<name>`, then remove the program.
```js
const was = game.setting('renderDistance'), fps = []
for (const chunks of [was, 3, was]) {
  game.setting('renderDistance', chunks)
  await diagnose.profile(2)                    // the world is drawn anew
  fps.push([chunks, (await diagnose.profile(5)).laps.per_second])
}
emit(fps)
```
A better value stays only when the player asked for it, as a program of one line: `game.setting('renderDistance', 8)`.

## 2. Find the lagging mod
`script {on: "Alex", code: "return (await diagnose.profile(10)).time.slice(0, 4)"}` while they play as when it lags. The first row's `mod` costs most, its
`chain` says who called whom. Then ask for what `slow` holds when it stutters. More in `diagnose`.

## 3. A personal panel
`data`: `{title: "My base", lines: ["Iron 212", "Wheat ripe"]}`; write `data: {lines: [...]}` from a rule or by yourself when something changes. `H` hides it.
```js
page.style(`.p { position: absolute; right: 8px; top: 8px; width: 150px; padding: 8px; background: #101626d0; border: 1px solid #ffcc40; color: #fff }
  .p b { color: #ffcc40 }`)
function Panel() {
  const { title, lines } = useData(), [at, go] = useState('')
  useEffect(() => { const t = setInterval(() => go(game.mc.player.blockPosition().toShortString()), 500); return () => clearInterval(t) }, [])
  return html`<div class="p"><b>${title}</b>${lines.map((l) => html`<div>${l}</div>`)}<div>${at} · ${game.mc.getFps()} fps</div></div>`
}
render(html`<${Panel} />`, document.body)
let shown = true
page.hud()
on('key:H', () => (shown = !shown) ? page.hud() : page.hide())
```

## 4. A shop with a server rule
`players: "all"`, `data`: `{goods: [{id: "sword", item: "minecraft:iron_sword", name: "Sword", price: 5}]}`. `B` opens it.
```js
page.style(`.w { position: absolute; left: 50%; top: 50%; width: 220px; margin: -70px 0 0 -110px; padding: 10px; background: #1b2140; border: 2px solid #ffcc40; color: #fff }
  .r { display: flex; align-items: center; gap: 8px; margin-top: 8px } .r span { flex: 1 } button { padding: 3px 8px; background: #3c7a3c; color: #fff } button:hover { background: #55a555 }`)
const me = game.mc.player.getName().getString()
function Shop() {
  const { goods, last } = useData()
  return html`<div class="w"><b>Smith</b>${goods.map((g) => html`<div class="r"><${Slot} item=${g.item} /><span>${g.name}</span>
    <button onClick=${() => emit({ buy: g.id })}>${g.price} gold</button></div>`)}
    ${last?.who === me && html`<div class="r">${last.said}</div>`}</div>`
}
render(html`<${Shop} />`, document.body)
on('key:B', () => page.window())
```
The price that counts is the rule's, one rule for each thing sold, the goods before the gold:
```
rule {action: "add", name: "smith-sword", on: "client/smith", when: {type: "event", "event.buy": "sword"}, then: [
  {command: "execute if score {player} gold matches 5.. run give {player} iron_sword"},
  {command: "execute if score {player} gold matches 5.. run scoreboard players remove {player} gold 5"},
  {file: {path: "client/smith", set: {data: {last: {who: "{player}", said: "Come again"}}}}}]}
```

## 5. A cutscene
The camera is vanilla's (`every_client`), the bars and the words are a program, and one script plays both, so everybody in the scene could do without
the program. An owner's script, `sync_ms: 500`, `args: {who: "Alex"}`; whatever happens, `finally` gives the view back.
```groovy
def who = args.who, page = '''
page.style(`.bar { position: absolute; left: 0; width: 100%; height: 44px; background: #000 } .say { position: absolute; bottom: 54px; width: 100%; text-align: center; color: #fff }`)
function Film() { return html`<div class="bar" style="top:0" /><div class="bar" style="bottom:0" /><div class="say">${useData().line}</div>` }
render(html`<${Film} />`, document.body)
page.hud()'''
def film = { more -> gm.call('file', [action: 'write', path: 'client/film', text: [players: [who]] + more]) }
def camera = { on -> gm.sync { server, g -> def p = g.player(who)
  p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCameraPacket(on ? p.level().getEntity(UUID.fromString('00000001-0000-0002-0000-000300000009')) : p)); 1 } }
gm.command("execute at $who run summon item_display ~ ~9 ~-12 {UUID:[I;1,2,3,9],teleport_duration:59,Rotation:[0f,30f]}")
try {
  def seen = film(code: page, data: [line: 'Long ago the mill stood here.'])
  gm.sleep(500); camera(true); gm.sleep(2500)
  gm.command("execute at $who run tp 00000001-0000-0002-0000-000300000009 ~12 ~4 ~-6 60 15")
  film(data: [line: 'Then the baron came.']); gm.sleep(3500)
  [without: seen.without]
} finally {
  camera(false); gm.call('file', [action: 'write', path: 'client/film', text: '']); gm.command('kill 00000001-0000-0002-0000-000300000009')
}
```

## 6. A mod's setting
`script {on: "Alex", code: "return game.settings('appleskin')"}` lists what a NeoForge mod keeps in its config, as `modid/file/path` (capitals count). Then
`game.setting('appleskin/appleskin-client/client.showSaturationHudOverlay', false)` in a kept program holds it; the player's file keeps
their own value, which returns when the program ends. A mod with a settings file of its own is not in the list: open its screen
and use `game.widgets()` and `game.click('Done')`, or tell them where to find it.

## 7. A board in the world
`players: "all"`, `data`: `{at: [0.5, 66, 5], yaw: 180, teams: {Red: 3, Blue: 5}}`; a rule on each goal writes `data: {teams: {Red: 4}}`. `scale` is blocks a pixel: this board is 3 blocks
wide. For who has no client part a `text_display` at another place.
```js
page.world({ at: data.at, yaw: data.yaw, width: 324, height: 184, scale: 0.01 })
page.style(`.b { width: 300px; height: 160px; padding: 12px; background: #2e1d0e; border: 4px solid #6b4a25; color: #f3e3c0 } .bar { height: 12px; background: #0008 } .bar div { height: 12px; background: #e6b84c; transition: width .5s }`)
function Board() {
  const { teams } = useData(), most = Math.max(1, ...Object.values(teams))
  return html`<div class="b"><h2>Arena</h2>${Object.entries(teams).map(([name, n]) => html`<div>${name}: ${n}<div class="bar"><div style=${{ width: n / most * 100 + '%' }} /></div></div>`)}</div>`
}
render(html`<${Board} />`, document.body)
```

## 8. A small game
`N` starts it, the arrows steer, Esc or a bite of the tail ends it. The score arrives as `event.score`: a client can send any number, so give no prize that matters for it.
```js
const N = 16, S = 12, spot = () => [Math.floor(Math.random() * N), Math.floor(Math.random() * N)]
page.style(`.g { position: absolute; left: 50%; top: 50%; width: ${N * S}px; margin: -${N * S / 2 + 10}px 0 0 -${N * S / 2}px; background: #10141f; border: 2px solid #55a555; color: #fff }`)
render(html`<div class="g"><div id="s">0</div><canvas id="c" width=${N * S} height=${N * S} /></div>`, document.body)
const g = document.querySelector('#c').getContext('2d'), score = document.querySelector('#s')
let snake, way, food, timer
const step = () => {
  const head = [(snake[0][0] + way[0] + N) % N, (snake[0][1] + way[1] + N) % N]
  if (snake.some(([x, y]) => x === head[0] && y === head[1])) return end()
  snake.unshift(head)
  if (head[0] === food[0] && head[1] === food[1]) food = spot(); else snake.pop()
  score.textContent = String(snake.length - 3)
  g.clearRect(0, 0, N * S, N * S)
  g.fillStyle = '#ff5a3c'; g.fillRect(food[0] * S, food[1] * S, S - 1, S - 1)
  g.fillStyle = '#55dd55'; for (const [x, y] of snake) g.fillRect(x * S, y * S, S - 1, S - 1)
}
const end = () => { clearInterval(timer); timer = 0; emit({ score: snake.length - 3 }) }
const start = () => { clearInterval(timer); snake = [[5, 8], [4, 8], [3, 8]]; way = [1, 0]; food = spot(); timer = setInterval(step, 120); page.window() }
const WAYS = { ArrowUp: [0, -1], ArrowDown: [0, 1], ArrowLeft: [-1, 0], ArrowRight: [1, 0] }
document.body.addEventListener('keydown', (e) => { const w = WAYS[e.key]; if (w && w[0] !== -way[0]) way = w; if (!timer && e.key === ' ') start() })
on('key:N', start)
on('close', () => { if (timer) end() })
```
