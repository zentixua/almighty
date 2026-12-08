<!-- markdownlint-disable MD033 -- the banner, badges, links and screenshot row are HTML -->
<p align="center"><img src="publish/brand/banner/readme-banner-1280x320.png"
  alt="Almighty: пиксельное облако с нимбом держит на верёвках парящий остров"></p>

<h1 align="center">Almighty</h1>

<p align="center"><b>Всемогущий ИИ для вашего сервера Minecraft.</b><br>
Minecraft 1.21.1 (NeoForge), 26.1.2 и 26.3 (NeoForge и Fabric). Только сервер.</p>

<p align="center">
<a href="https://github.com/zentixua/almighty/releases"><img alt="Последний выпуск"
  src="https://img.shields.io/github/v/release/zentixua/almighty?include_prereleases"></a>
<a href="LICENSE"><img alt="Лицензия: GPL-3.0-only" src="https://img.shields.io/github/license/zentixua/almighty"></a>
<a href="https://github.com/zentixua/almighty/actions/workflows/build.yml"><img alt="Сборка"
  src="https://github.com/zentixua/almighty/actions/workflows/build.yml/badge.svg"></a>
</p>

<p align="center">
<a href="https://github.com/zentixua/almighty/releases">Скачать</a> ·
<a href="docs/ru/README.md">Документация</a> ·
<a href="docs/ru/guide/getting-started.md">Быстрый старт</a> ·
<a href="docs/ru/connect/README.md">Подключение агента</a> ·
<a href="docs/ru/releases/">Список изменений</a> ·
<a href="README.md">English</a>
</p>

Almighty даёт вашему серверу Minecraft ИИ-ведущего, который видит мир, говорит с игроками, строит, проводит события и
играет своими ботами. Он для владельцев, которым нужен ведущий, с которым могут говорить игроки: его ведёт хост
ведущего или приложение-агент, которым вы уже пользуетесь, например Claude Code или Codex. Вы решаете, сколько этой
силы он использует, для кого и где, а каждый блок, который он меняет, записывается, и его можно вернуть.

<table>
<tr>
<td width="33%"><img src="docs/images/views-eye.png"
  alt="Вид глазами бота, который стоит над аэродромом с авиалайнером"></td>
<td width="33%"><img src="docs/images/views-map.png" alt="Карта того же аэродрома сверху с сеткой чанков"></td>
<td width="33%"><img src="docs/images/views-look.png" alt="Авиалайнер и ангар за ним сбоку"></td>
</tr>
<tr>
<td>Что видит бот</td>
<td>Карта района</td>
<td>Вид на рамку сбоку</td>
</tr>
</table>

## Возможности

- **[Режим ведущего](docs/ru/guide/game-master.md):** игроки пишут `/gm` или его имя; он отвечает в чате.
- **[Разум на каждого игрока](docs/ru/guide/many-players.md):** с хостом каждому игроку и игре отвечают отдельно.
- **[Права](docs/ru/guide/permissions.md):** одна таблица прав, пресеты, роли, зоны, квоты, приваты, LuckPerms.
- **[Стройка с откатом](docs/ru/guide/security.md#откат-журнал-и-красная-кнопка):** миллионы блоков, всё в журнале.
- **[Карты и виды](docs/reference/tools.md#view)** (на английском): карты, виды сбоку и глаза бота в любом месте.
- **[Боты-игроки](docs/reference/tools.md#bot)** (на английском): с пометкой `[bot]`; ходят, строят, летают.
- **[Скрипты и правила](docs/reference/tools.md#rule)** (на английском): Groovy на любое событие игры и модов.
- **[Любая сборка](docs/develop/mod-authors.md)** (на английском): он читает моды, блоки, предметы, рецепты и памятки.
- **[Голос](docs/ru/features/voice.md):** игроки с клиентской частью говорят вместо того, чтобы писать.
- **[Другие моды](docs/ru/guide/getting-started.md#необязательные-моды):** LuckPerms, приваты, Immersive Aircraft…

## Быстрый старт

1. Положите jar для вашей версии Minecraft и загрузчика ([требования](#требования)) в `mods/` и запустите сервер.
2. Скажите агенту на той же машине: «подключись к моему серверу Minecraft по адресу <http://127.0.0.1:25650/mcp>».
3. Приложение откроет страницу входа с кодом; наберите в игре `/almighty approve <код>` как проверенный оператор
   уровня 4. На новом сервере это делает вас владельцем, а приложение — вашим собственным.

Потом попросите «покажи карту спавна». Подробно: [Первые шаги](docs/ru/guide/getting-started.md).

## Требования

| Minecraft | Загрузчик | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 или новее | 21 | `almighty-<версия>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 или новее | 25 | `almighty-<версия>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 или новее, Fabric API 0.155.3 или новее | 25 | `almighty-<версия>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 или новее | 25 | `almighty-<версия>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 или новее, Fabric API 0.167.0 или новее | 25 | `almighty-<версия>+26.3-fabric.jar` |

Игроки заходят с обычным клиентом; тот же jar в клиенте добавляет [голос](docs/ru/players/voice.md). Разумам ведущего
нужен [хост ведущего](docs/ru/guide/many-players.md) (Node.js 22.12 или новее, кредиты Claude API или подписка
Claude); любой другой агент — [MCP-приложение](docs/ru/connect/README.md) на компьютере, которым вы управляете.

## Документация

| Я хочу… | Читайте |
|---|---|
| Знать, что могут игроки на сервере с Almighty | [Команды для всех игроков](docs/ru/reference/commands.md#для-всех-игроков) |
| Поставить мод и подключить первого агента | [Первые шаги](docs/ru/guide/getting-started.md) |
| Подключить конкретное приложение | [Подключение агента](docs/ru/connect/README.md) |
| Решить, кто что может поручить агенту | [Права и политика](docs/ru/guide/permissions.md) |
| Знать, что может пойти не так и что защищает сервер | [Безопасность](docs/ru/guide/security.md) |
| Найти команду или настройку | [Команды](docs/ru/reference/commands.md) · [Настройки](docs/ru/guide/configuration.md) |
| Всё остальное | [Документация](docs/ru/README.md) |

## Об ИИ

- **В моде нет ИИ-модели, и он не обращается ни к какому ИИ-сервису.** Разумы хоста ведущего работают под вашей
  учётной записью Anthropic, а любой другой агент — приложение, которое вы запускаете под своей учётной записью у его
  создателя (Anthropic, OpenAI или модель на вашем компьютере); расход и условия использования — ваши.
- **То, что читает агент, уходит к поставщику его модели.** Агент может читать мир, имена игроков, UUID, координаты
  и инвентари, публичный чат, команды, которые набирают игроки, и сообщения `/gm`; личные сообщения между игроками до
  него не доходят. Сервер сообщает каждому вошедшему игроку, что ИИ-ведущий читает общий чат и действует по
  обращённым к нему сообщениям.
- **Боты помечены** `[bot]`, если вы не открыли право `almighty.bots.disguise` (по умолчанию оно только ваше); тогда
  входящим игрокам об этом говорят, а у бота всё равно свой UUID, и он уступает имя, когда заходит его владелец.
- **Сам Almighty ни к чему в интернете не обращается**, кроме публичного описания приложения во время входа и
  запроса скина у Mojang для бота со скином игрока; с голосом клиенты игроков передают речь в ElevenLabs по вашему
  ключу. Телеметрии нет ([подробнее](docs/ru/guide/security.md#что-такое-ии)).

## Помощь

[Где получить помощь](SUPPORT.md) (на английском) · [Если что-то не работает](docs/ru/help/troubleshooting.md) ·
[Частые вопросы](docs/ru/help/faq.md) ·
[Сообщить об ошибке](https://github.com/zentixua/almighty/issues/new?template=bug.yml) ·
[Безопасность](SECURITY.md) (на английском)

## Участие

Сборка, тесты, пулл-реквесты, правила документации (на английском): [CONTRIBUTING.md](CONTRIBUTING.md) ·
[Правила поведения](CODE_OF_CONDUCT.md)

## Лицензия

Автор — ZentixUA. [GPL-3.0-only](LICENSE). Внутри: Groovy 4 (Apache-2.0); в jar для Fabric — NightConfig (LGPL-3.0).
