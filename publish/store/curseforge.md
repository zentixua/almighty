# Almighty: AI Game Master

![Almighty: an AI game master for your server](https://raw.githubusercontent.com/zentixua/almighty/v1.0.0-alpha.7/publish/brand/store/curseforge-header-1600x400.png)

An AI game master for your Minecraft server. Minecraft 1.21.1, 26.1.2, 26.3 and 26.4.1, on NeoForge and Fabric.

Almighty puts an AI game master into your Minecraft, on a server or in your own world. It thinks with Claude, on your own
Claude subscription or API key. It sees the world, talks to players, builds, runs events and plays alongside you with its
own bot players. You decide how much of that it may do, for whom and where. Other players install nothing.

## Features

### What the game master can do

- **See the world:** a top-down map, a building from any side, or the view through any player's or bot's eyes.
- **Follow the game:** chat, joins, deaths, advancements and player commands reach it as they happen.
- **Talk to players:** in chat, as a title or above the hotbar. Players can write to it privately with
  `/gm <text>`, or address it by name in chat ("Almighty" by default). By default, each player who joins is told that an AI
  reads the public chat and acts on messages addressed to it.
- **Build:** from a few blocks up to two million, placed a little each tick so the server keeps running.
- **Run the game:** commands, items for players, and rules that react to events of the game and of other mods.
- **Learn your modpack:** blocks, items, recipes, loot tables, advancements and commands of every installed mod, read
  from the running server.
- **Play alongside you:** bot players that walk, mine, build, open chests, ride horses, camels, pigs, striders and
  boats, and fly Immersive Aircraft planes. A bot uses only what a real player's client can send.

![What a bot sees: the eye view of an airport, drawn by the server, with the crosshair in the middle](https://raw.githubusercontent.com/zentixua/almighty/v1.0.0-alpha.7/docs/images/views-eye.png)

![The map view: an airport from above, drawn like a vanilla map](https://raw.githubusercontent.com/zentixua/almighty/v1.0.0-alpha.7/docs/images/views-map.png)

### You decide what it may do

- **A request is not an order:** when a player asks for something, the game master acts with that player's rights,
  never more.
- **Presets:** a new server starts as `friends`: players with a verified Minecraft account talk to the game master,
  and on its own it acts as a member would. On a public server, use `public`: everyone talks to it, and on its own it
  acts as a guest would. On `private`, only the owners talk to it, and on its own it acts with its full rights.
- **Confirmation:** a request within the player's rights runs at once; what you list under `confirm_first` waits until
  the player who asked presses [Allow] in chat, or in a dialog on 26.x; the question is in the player's game language,
  English or Russian. A request beyond the player's rights, or a call
  beyond the game master's own rights, is refused, unless you list its kind under `ask_admin`; then an admin can
  approve it with one click, and the owners online are told of every such decision.
- **Roles:** owner, admin, builder, member and guest. Give one for a while with `/almighty role <player> builder 3h`
  or by asking ("make Bob a builder until 23:00"), or let LuckPerms decide through the `almighty.*` permissions, on
  NeoForge also for one zone only (`almighty:zone=<zone>`).
- **Zones, quotas and claims:** keep spawn free of building, give the game master an arena, limit blocks and items per
  player per hour (LuckPerms can set a player's own limit). With Open Parties and Claims, FTB Chunks or, on Fabric,
  any protection mod that uses the Common Protection API, it changes blocks for a player, by building or by commands,
  only where that player may build, and on its own only outside claims.
- **Limits:** command blocks, spawners, barriers and similar blocks are never built for a player, and items go only
  to the player who asked.
- **Ask in words:** tell the game master "deny building at spawn" and it changes the policy for you. Anything it
  proposes on its own that grants more waits for your confirmation.

### Safe for your server

- **Undo:** every block the game master changes is saved to disk, even if the server crashes mid-build. Any change can
  be undone, chests with their contents; what players built or stored since stays as it is. A player who asked for
  something gets a "Done for you … [Undo]" line in chat; one click on [Undo] takes it back. Building and undo never
  drop free items.
- **Pause:** `/almighty pause` stops one agent or all of them at once; players who write to the game master meanwhile
  are told it is paused. `/almighty log` shows what they did and what was refused.
- **Bots are marked:** `[bot]` before their names in the tab list and chat. Unless you allow it, a bot cannot take
  the name or skin of a player your server knows.
- **No lag:** game master work gets a fixed 3 ms per tick. Several agents
  share that time equally, and limits on calls a minute and waiting jobs (below the owner also on bot time and
  script time) keep one agent from crowding out the rest. Commands known to crash or freeze a server are refused
  for every agent.

## What it is, plainly

Almighty is remote control of your server by an AI agent that you, the owner, run. It opens a small web endpoint on
the server, by default only on `127.0.0.1`, the server machine itself. The program that runs the game master connects to it from the same machine. An app of your own may connect too: it signs in
with a four-digit code that you type on the server, or with a token you made for it with `/almighty agent add`; no app
gets in otherwise, and you can revoke one at any time with `/almighty revoke`. `allow_from` in
`config/almighty/policy.toml` limits the addresses an app may connect from. The endpoint is reachable from the
internet only if you put it there: use your own HTTPS reverse proxy or tunnel, or give it your certificate, and never
open a plain port. The mod refuses plain HTTP anywhere but the server machine itself, unless you allow it for a
private container network with `bridge.allow_plain_http_off_loopback = true`.

By default, only the owner may run Groovy scripts, on every preset (a permissions plugin can grant it to others,
and builders may run scripts the owner approved by name). With scripts on, the owner's agent can run any code
on the server machine with the rights of the user running the server: files, processes, network. Set
`scripts.enabled = false` if you do not need them. The server itself goes online only to read a signing-in app's
public description and to look up a Minecraft skin when the agent asks for a bot with a player's skin.

### The program beside the mod

The mod cannot think by itself. The game master runs in a separate program, the GM host, on the same machine:

- **What it is:** an open source Node.js program from the same repository, which runs Claude Code, Anthropic's own agent.
  It takes about 550 MB on disk.
- **Why it is needed:** it holds the conversation with each player and asks the AI model what to do. Without it the mod
  works, but nobody answers.
- **How it gets there:** you install it yourself, with one command from our site. The mod downloads nothing. It only
  starts the installed program with your server or world and stops it with them.
- **It updates itself:** when the mod has a new version, the program downloads its own matching version, from this
  project's GitHub releases and Anthropic's package.
- **Your sign-in stays out of the mod:** you sign in to Claude in the installer. The mod never sees the sign-in or key.

## Getting started

1. Stop the server and open a terminal in its folder. To play alone, open a terminal anywhere.
2. Run the command, on Linux and macOS:

   ```
   curl -fsSL https://zentixua.github.io/almighty/install.sh | bash
   ```

   On Windows, in PowerShell or the command prompt:

   ```
   powershell -ExecutionPolicy ByPass -c "irm https://zentixua.github.io/almighty/install.ps1 | iex"
   ```

   It asks how you want to pay: your Claude subscription or an API key. On a server it also puts the right jar into
   `mods`; to play alone, add this mod in your launcher.
3. Start the server or open your world and write `/gm hello`. When the game master answers, you are done.

To update, run the same command again, or update the mod as usual: the program follows it.

A rented panel without a terminal works too: the command makes one archive on your own PC, and you upload it. Steps for
every case: [Installation](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/install/README.md).

You can also connect an agent app of your own, such as Claude Code, Codex, Cursor or a local model:
[Connect your agent](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/connect/README.md).

## Requirements and dependencies

**Minecraft 1.21.1 · NeoForge 21.1.264+ · Java 21**

**Minecraft 26.1.2 · NeoForge 26.1.2.130+ or Fabric Loader 0.20.1+ with Fabric API 0.155.3+ · Java 25**

**Minecraft 26.3 · NeoForge 26.3.0.118+ or Fabric Loader 0.20.1+ with Fabric API 0.167.0+ · Java 25**

**Minecraft 26.4.1 · NeoForge 26.4.1.5-beta+ or Fabric Loader 0.20.1+ with Fabric API 0.170.0+ · Java 25**

Almighty needs its GM host, which the command in "Getting started" installs, and a Claude subscription or API key. Players join with a plain client. The same jar on a client is optional and adds voice and programs in that player's game. No other mods are required (on Fabric, only Fabric API). Immersive
Aircraft (1.21.1, 26.1.2), Sable (1.21.1), Open Parties and Claims (up to 26.3), FTB Chunks (1.21.1, 26.1.2), protection mods
that use the Common Protection API (Fabric) and LuckPerms are optional; their support loads only when they are
installed.

## FAQ

**NeoForge or Fabric?** Both, from 26.1.2. Minecraft 1.21.1 is NeoForge only. NeoForge for 26.4.1 is itself a beta, and LuckPerms is not tested there yet.

**Does it include an AI?** No. The mod contains no AI model. The program beside it runs Claude Code on your own Claude
subscription or API key. You can connect another agent app or a local model as well.

**What does it cost?** The mod is free. Anthropic bills the model, by your plan or by use. A new install with an API key
stops at 5 US dollars an hour. For a public server take the key: a subscription is meant for personal use.

**Client or server?** Server, or your own single-player and LAN world. Players who join need nothing; installed on their client too, the jar adds voice and programs in that player's game.

**How demanding is it?** Game master work is capped at 3 ms per tick, whatever the server's load. Each bot
costs about as much as a player.

**How do I protect builds?** Set zones in `config/almighty/policy.toml`, or ask the game master to. With Open
Parties and Claims, FTB Chunks or a protection mod that uses the Common Protection API, claims are respected. Blocks the game master changed can be put back with undo.

**Can I use it in a modpack?** Yes, under the GPL-3.0 license. Mark it as server-side.

**I make mods. Can the game master learn mine?** It already reads your blocks, items, recipes and commands from the
running server. To explain more, ship a note at `data/<namespace>/almighty/notes/<name>.md`; see
[For mod and datapack authors](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/develop/mod-authors.md).

## Author and AI disclosure

I'm the author and designer of Almighty. The concept (an AI with absolute power over the game, and an owner who decides
how much of it is used), the principles it is built on, the way permissions work and the direction of the architecture
are mine. I play it with friends on my own server and decide what goes into each version. The mod is developed with the
use of AI: the code and texts are written with Claude Code under my direction.

- **AI functionality:** the mod exists so that an AI agent, run by the server owner, can act on the server. The mod
  itself contains no AI model and sends nothing to any AI service; the program beside it, which you install, talks to
  Anthropic under your own account.
- **External system interactions:** the web endpoint described above; starting and stopping the installed GM host; the sign-in, which reads the signing-in app's
  public HTTPS description; Mojang profile lookups for bot skins given as an account name; and code on the server
  machine through Groovy scripts, on by default and, unless you grant them, for the owner's agent only.
- **Images:** the icon and banners are pixel art drawn by small programs, with no image generation; the other
  pictures are rendered by the mod itself on a server.

## Links

[Guide](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/README.md) · [Permissions](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/admin/permissions.md) · [FAQ](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/help/faq.md) · [Issues](https://github.com/zentixua/almighty/issues) · [Source](https://github.com/zentixua/almighty)

## License and credits

Made by ZentixUA. [GPL-3.0-only](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/LICENSE). Includes Groovy 4,
QuickJs4J, Endive and webp (Apache License 2.0), JLayer and a changed ApricityUI (LGPL-2.1); the Fabric build also includes NightConfig (LGPL-3.0).

---

# Almighty: ИИ-ведущий

Всемогущий ИИ для вашего сервера Minecraft. Minecraft 1.21.1, 26.1.2, 26.3 и 26.4.1, на NeoForge и Fabric.

Almighty приводит в ваш Minecraft ИИ-ведущего, на сервер или в ваш собственный мир. Думает он с помощью Claude, по вашей
подписке Claude или ключу API. Он видит мир,
говорит с игроками, строит, устраивает события и играет рядом с вами своими ботами. Что из этого ему можно, для кого
и где, решаете вы. Другим игрокам ничего ставить не нужно.

## Возможности

### Что умеет ведущий

- **Видит мир:** карта сверху, постройка с любой стороны или вид глазами любого игрока или бота.
- **Следит за игрой:** чат, входы, смерти, достижения и команды игроков приходят к нему сразу.
- **Говорит с игроками:** в чате, заголовком или над хотбаром. Игроки могут написать ему лично командой
  `/gm <текст>` или позвать по имени в чате (по умолчанию «Almighty» или «алмайти»). По умолчанию каждому вошедшему игроку сообщают, что
  ИИ читает общий чат и действует по обращённым к нему сообщениям.
- **Строит:** от пары блоков до двух миллионов, понемногу каждый тик, так что сервер продолжает работать.
- **Управляет игрой:** команды, предметы для игроков и правила, которые реагируют на события игры и других модов.
- **Изучает вашу сборку:** блоки, предметы, рецепты, таблицы добычи, достижения и команды каждого установленного мода,
  прямо с работающего сервера.
- **Играет рядом с вами:** боты-игроки ходят, копают, строят, открывают сундуки, ездят на лошадях, верблюдах,
  свиньях, страйдерах и в лодках и летают на самолётах Immersive Aircraft. Бот пользуется только тем, что может
  отправить клиент настоящего игрока.

### Что ему можно, решаете вы

- **Просьба — не приказ:** когда игрок о чём-то просит, ведущий действует с правами этого игрока, и не больше.
- **Пресеты:** новый сервер начинает с `friends`: с ведущим говорят игроки с подтверждённым аккаунтом Minecraft, а
  сам по себе он действует как участник. На публичном сервере ставьте `public`: говорить с ним может любой, а сам по
  себе он действует как гость. На `private` с ним говорят только владельцы, а сам по себе он действует со всеми
  своими правами.
- **Подтверждение:** просьба в пределах прав игрока выполняется сразу; то, что вы перечислите в `confirm_first`, ждёт,
  пока попросивший нажмёт [Разрешить] в чате или, на 26.x, в диалоге; вопрос задаётся на языке игры игрока, английском
  или русском. Просьба сверх прав игрока или вызов сверх собственных прав ведущего
  отклоняется, если только вы не впишете его вид в `ask_admin`; тогда его одним нажатием может одобрить админ, а
  владельцам в игре сообщают о каждом таком решении.
- **Роли:** владелец, админ, строитель, участник и гость. Роль на время даёт `/almighty role <игрок> builder 3h` или
  просьба («сделай Bob строителем до 23:00»), или решает LuckPerms через права `almighty.*`, на NeoForge также только
  для одной зоны (`almighty:zone=<зона>`).
- **Зоны, квоты и приваты:** не строить на спавне, отдать ведущему арену, ограничить блоки и предметы на игрока в час
  (LuckPerms может задать игроку его собственный лимит). С Open Parties and Claims, FTB Chunks или, на Fabric, любым
  модом защиты, который использует Common Protection API, он меняет блоки для игрока, стройкой или командами, только
  там, где тот сам может строить, а сам по себе — только вне приватов.
- **Ограничения:** командные блоки, спавнеры, барьеры и подобные блоки для игроков не строятся никогда, а предметы
  получает только тот, кто попросил.
- **Словами:** скажите ведущему «запрети строить на спавне», и он сам поменяет политику. Всё, что он предлагает
  сам и что расширяет права, ждёт вашего подтверждения.

### Безопасно для сервера

- **Откат:** каждый блок, который меняет ведущий, сохраняется на диск, даже если сервер упадёт посреди стройки. Любое
  изменение можно откатить, сундуки — вместе с содержимым; то, что игроки с тех пор построили или положили, остаётся
  как есть. Игрок, который попросил, получает в чате строку «Сделано по вашей просьбе: … [Отменить]»; одно нажатие на
  [Отменить] всё возвращает. Стройка и откат никогда не роняют лишних предметов.
- **Пауза:** `/almighty pause` останавливает одного агента или всех сразу; игрокам, которые пишут ведущему в это
  время, сообщают, что он на паузе. `/almighty log` показывает, что они сделали и в чём им отказали.
- **Боты помечены:** `[bot]` перед именем в списке игроков и в чате. Если вы не разрешили, бот не может взять имя
  или скин игрока, которого знает ваш сервер.
- **Без лагов:** работе ведущего — постоянные 3 мс на тик. Несколько агентов делят
  это время поровну, а ограничения на вызовы в минуту и ждущие задания (ниже владельца ещё на время ботов и
  скриптов) не дают одному агенту вытеснить остальных. Команды, которые роняют или вешают сервер, запрещены всем
  агентам.

## Что это, простыми словами

Almighty — это управление вашим сервером со стороны ИИ-агента, которого запускаете вы, владелец. Мод открывает на
сервере небольшой веб-вход, по умолчанию только на `127.0.0.1`, то есть на самой машине сервера. К нему с той же машины
подключается программа, которая ведёт игру. Можно подключить и своё приложение: оно входит по четырёхзначному коду, который вы вводите на сервере, или по токену, который
вы сделали для него командой `/almighty agent add`; иначе не войдёт ни одно приложение, а отозвать доступ можно в
любой момент командой `/almighty revoke`. `allow_from` в `config/almighty/policy.toml` ограничивает адреса, с которых
может подключаться приложение. Из интернета вход доступен, только если вы сами его туда вывели: через свой обратный
прокси или туннель с HTTPS или со своим сертификатом, но никогда не открытым портом. Обычный HTTP мод отклоняет везде,
кроме самой машины сервера, если только вы не разрешите его для частной сети контейнера:
`bridge.allow_plain_http_off_loopback = true`.

По умолчанию скрипты Groovy запускает только владелец, на любом пресете (плагин прав может разрешить их другим, а
строители могут запускать скрипты, которые владелец одобрил по имени). При включённых скриптах агент владельца может выполнить
любой код на машине сервера с правами пользователя, от которого запущен сервер: файлы, процессы, сеть. Если они не
нужны, задайте `scripts.enabled = false`. Сам сервер выходит в сеть, только чтобы прочитать публичное описание
входящего приложения и найти скин Minecraft, когда агент просит бота со скином игрока.

### Программа рядом с модом

Сам мод думать не умеет. Ведущий работает в отдельной программе, хосте ведущего, на той же машине:

- **Что это:** программа на Node.js с открытым кодом из того же репозитория; она запускает Claude Code, агента самой
  Anthropic. На диске занимает около 550 МБ.
- **Зачем она нужна:** она ведёт разговор с каждым игроком и спрашивает у ИИ-модели, что делать. Без неё мод работает,
  но никто не отвечает.
- **Как она появляется:** вы ставите её сами, одной командой с нашего сайта. Мод ничего не скачивает. Он только
  запускает установленную программу вместе с сервером или миром и останавливает вместе с ними.
- **Она обновляется сама:** когда у мода новая версия, программа скачивает свою такую же из выпусков этого проекта на
  GitHub и пакета Anthropic.
- **Ваш вход не попадает в мод:** в Claude вы входите в установщике. Мод никогда не видит ни входа, ни ключа.

## Начало работы

1. Остановите сервер и откройте терминал в его папке. Чтобы играть одному, откройте терминал где угодно.
2. Выполните команду, в Linux и macOS:

   ```
   curl -fsSL https://zentixua.github.io/almighty/install.sh | bash
   ```

   В Windows, в PowerShell или командной строке:

   ```
   powershell -ExecutionPolicy ByPass -c "irm https://zentixua.github.io/almighty/install.ps1 | iex"
   ```

   Она спросит, чем платить: подпиской Claude или ключом API. На сервере она ещё положит нужный jar в `mods`; чтобы
   играть одному, добавьте этот мод в лаунчере.
3. Запустите сервер или откройте свой мир и напишите `/gm привет`. Ведущий ответил — готово.

Чтобы обновить, выполните ту же команду ещё раз или обновите мод как обычно: программа последует за ним.

Подойдёт и арендованная панель без терминала: команда сделает на вашем ПК один архив, а вы его загрузите. Шаги для
каждого случая: [Установка](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/ru/install/README.md).

Можно подключить и своё приложение-агент, например Claude Code, Codex, Cursor или локальную модель:
[Подключение агента](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/ru/connect/README.md).

## Требования и зависимости

**Minecraft 1.21.1 · NeoForge 21.1.264+ · Java 21**

**Minecraft 26.1.2 · NeoForge 26.1.2.130+ или Fabric Loader 0.20.1+ с Fabric API 0.155.3+ · Java 25**

**Minecraft 26.3 · NeoForge 26.3.0.118+ или Fabric Loader 0.20.1+ с Fabric API 0.167.0+ · Java 25**

**Minecraft 26.4.1 · NeoForge 26.4.1.5-beta+ или Fabric Loader 0.20.1+ с Fabric API 0.170.0+ · Java 25**

Almighty нужен хост ведущего, который ставит команда из раздела «Начало работы», и подписка Claude или ключ API. Игроки заходят обычным клиентом. Тот же jar в клиенте необязателен и добавляет голос и программы ведущего в игре этого игрока. Другие моды не нужны (на Fabric — только Fabric API). Immersive Aircraft
(1.21.1, 26.1.2), Sable (1.21.1), Open Parties and Claims (до 26.3), FTB Chunks (1.21.1, 26.1.2), моды защиты, которые
используют Common Protection API (Fabric), и LuckPerms необязательны; их поддержка загружается, только если они
установлены.

## Вопросы

**NeoForge или Fabric?** Оба, начиная с 26.1.2. Minecraft 1.21.1 — только NeoForge. NeoForge для 26.4.1 сам ещё бета, и LuckPerms там ещё не проверен.

**Внутри есть ИИ?** Нет. ИИ-модели в моде нет. Программа рядом с ним запускает Claude Code по вашей подписке Claude или
ключу API. Можно подключить и другое приложение-агент или локальную модель.

**Сколько это стоит?** Мод бесплатный. За модель берёт деньги Anthropic, по вашему плану или по расходу. Новая установка
с ключом API останавливается на 5 долларах США в час. Для публичного сервера берите ключ: подписка рассчитана на личное
пользование.

**Клиент или сервер?** Сервер или ваш собственный мир, одиночный или по LAN. Тем, кто заходит, ничего не нужно; установленный и в клиент, тот же jar добавляет голос и программы ведущего в игре этого игрока.

**Насколько он тяжёлый?** Работа ведущего ограничена 3 мс на тик, какой бы ни была нагрузка сервера. Каждый бот стоит
серверу примерно как игрок.

**Как защитить постройки?** Задайте зоны в `config/almighty/policy.toml` или попросите об этом ведущего. С Open
Parties and Claims, FTB Chunks или модом защиты, который использует Common Protection API, приваты соблюдаются. Блоки, которые поменял ведущий, можно вернуть откатом.

**Можно в сборку?** Да, по лицензии GPL-3.0. Отметьте его как серверный.

**Я делаю моды. Ведущий разберётся в моём?** Он уже читает ваши блоки, предметы, рецепты и команды с работающего
сервера. Чтобы объяснить больше, положите заметку в `data/<namespace>/almighty/notes/<name>.md`; см.
[Авторам модов и датапаков](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/develop/mod-authors.md) (на английском).

## Автор и раскрытие об ИИ

Я автор и дизайнер Almighty. Концепция (ИИ с абсолютной властью над игрой и владелец, который решает, какая её часть
применяется), принципы, на которых мод построен, устройство прав и направление архитектуры мои. Я играю с ним с друзьями
на своём сервере и решаю, что войдёт в каждую версию. Мод разрабатывается с помощью ИИ: код и тексты пишутся в Claude
Code под моим руководством.

- **ИИ-функции:** мод существует, чтобы ИИ-агент, которого запускает владелец сервера, мог действовать на сервере. В самом
  моде нет модели ИИ, и он ничего не отправляет ни в какой ИИ-сервис; программа рядом с ним, которую ставите вы,
  обращается к Anthropic под вашей учётной записью.
- **Внешние системы:** веб-вход, описанный выше; запуск и остановка установленного хоста ведущего; вход приложения, при котором читается его публичное описание по
  HTTPS; запросы профилей Mojang для скинов ботов, заданных именем аккаунта; и код на машине сервера через скрипты
  Groovy, по умолчанию включённые и, если вы не разрешили иначе, доступные только агенту владельца.
- **Картинки:** иконка и баннеры — пиксель-арт, нарисованный небольшими программами, без генерации изображений;
  остальные картинки нарисовал сам мод на сервере.

## Ссылки

[Руководство](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/ru/README.md) · [Права](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/ru/admin/permissions.md) · [Вопросы и ответы](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/docs/ru/help/faq.md) · [Ошибки](https://github.com/zentixua/almighty/issues) · [Исходный код](https://github.com/zentixua/almighty)

## Лицензия и благодарности

Автор — ZentixUA. [GPL-3.0-only](https://github.com/zentixua/almighty/blob/v1.0.0-alpha.7/LICENSE). Включает Groovy 4,
QuickJs4J, Endive и webp (Apache License 2.0), JLayer и изменённый ApricityUI (LGPL-2.1); сборка для Fabric также включает NightConfig (LGPL-3.0).
