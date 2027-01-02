<!-- markdownlint-disable MD033 -- the banner, badges, links and screenshot row are HTML -->
<p align="center"><img src="publish/brand/banner/readme-banner-1280x320.png"
  alt="Almighty: пиксельное облако с нимбом держит на верёвках парящий остров"></p>

<h1 align="center">Almighty</h1>

<p align="center"><b>Всемогущий ИИ для вашего сервера Minecraft.</b><br>
Minecraft 1.21.1 (NeoForge), 26.1.2, 26.3 и 26.4.1 (NeoForge и Fabric; NeoForge для 26.4.1 сам ещё бета). Только сервер.</p>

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
<a href="docs/ru/start/quick-start.md">Быстрый старт</a> · <a href="docs/ru/players/README.md">Игрокам</a> ·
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

- **[Режим ведущего](docs/ru/features/game-master.md):** игроки пишут `/gm` или его имя; он отвечает в чате.
- **[Разум на каждого игрока](docs/ru/features/games.md):** с хостом каждому игроку и игре отвечают отдельно.
- **[Права](docs/ru/admin/permissions.md):** одна таблица прав, пресеты, роли, зоны, квоты, приваты, LuckPerms.
- **[Стройка с откатом](docs/ru/features/building.md):** миллионы блоков, всё в журнале.
- **[Карты и виды](docs/ru/features/views.md):** карты, виды сбоку и глаза бота в любом месте.
- **[Боты-игроки](docs/ru/features/bots.md):** с пометкой `[bot]`; ходят, строят, летают.
- **[Скрипты и правила](docs/ru/features/scripts-and-rules.md):** Groovy на любое событие игры и модов.
- **[Любая сборка](docs/develop/mod-authors.md)** (на английском): он читает моды, блоки, предметы, рецепты и памятки.
- **[Программы на клиентах](docs/ru/features/client-programs.md):** окна, панели и поиск тормозов в игре у игроков с
  клиентской частью.
- **[Голос](docs/ru/features/voice.md):** игроки с клиентской частью говорят вместо того, чтобы писать.
- **[Другие моды](docs/ru/features/compatibility.md):** LuckPerms, приваты, Immersive Aircraft…

## Быстрый старт

1. Положите jar для вашей версии Minecraft и загрузчика ([требования](#требования)) в `mods/` и запустите сервер.
2. Скажите агенту на той же машине: «подключись к моему серверу Minecraft по адресу <http://127.0.0.1:25650/mcp>».
3. Приложение откроет страницу входа с кодом; наберите в игре `/almighty approve <код>` как проверенный оператор
   уровня 4. На новом сервере это делает вас владельцем, а приложение — вашим собственным.

Потом попросите «покажи карту спавна». Подробно: [Быстрый старт](docs/ru/start/quick-start.md).

## Требования

<!-- generated:requirements -->
| Minecraft | Загрузчик | Java | Jar |
|---|---|---|---|
| 1.21.1 | NeoForge 21.1.264 или новее | 21 | `almighty-<версия>+1.21.1-neoforge.jar` |
| 26.1.2 | NeoForge 26.1.2.130 или новее | 25 | `almighty-<версия>+26.1.2-neoforge.jar` |
| 26.1.2 | Fabric Loader 0.20.1 или новее, с [Fabric API](https://modrinth.com/mod/fabric-api) 0.155.3 или новее | 25 | `almighty-<версия>+26.1.2-fabric.jar` |
| 26.3 | NeoForge 26.3.0.118 или новее | 25 | `almighty-<версия>+26.3-neoforge.jar` |
| 26.3 | Fabric Loader 0.20.1 или новее, с [Fabric API](https://modrinth.com/mod/fabric-api) 0.167.0 или новее | 25 | `almighty-<версия>+26.3-fabric.jar` |
| 26.4.1 | NeoForge 26.4.1.5-beta или новее | 25 | `almighty-<версия>+26.4.1-neoforge.jar` |
| 26.4.1 | Fabric Loader 0.20.1 или новее, с [Fabric API](https://modrinth.com/mod/fabric-api) 0.170.0 или новее | 25 | `almighty-<версия>+26.4.1-fabric.jar` |
<!-- /generated -->

Игроки заходят с обычным клиентом; тот же jar в клиенте добавляет [голос](docs/ru/players/voice.md) и
[программы на клиенте](docs/ru/features/client-programs.md). Разумам ведущего
нужен [хост ведущего](docs/ru/install/gm-host.md)
(Node.js <!-- generated:host-node -->22.12<!-- /generated --> или новее, кредиты Claude API или подписка
Claude); любой другой агент — [MCP-приложение](docs/ru/connect/README.md) на компьютере, которым вы управляете.

## Документация

| Я хочу… | Читайте |
|---|---|
| Играть на сервере с Almighty | [Игрокам](docs/ru/players/README.md) |
| Поставить мод и подключить первого агента | [Быстрый старт](docs/ru/start/quick-start.md) |
| Подключить конкретное приложение | [Подключение агента](docs/ru/connect/README.md) |
| Решить, кто что может поручить агенту | [Права и политика](docs/ru/admin/permissions.md) |
| Знать, что может пойти не так и что защищает сервер | [Безопасность](docs/ru/admin/safety.md) |
| Найти команду или настройку | [Команды](docs/ru/reference/commands.md) · [Настройки](docs/ru/reference/configuration.md) |
| Всё остальное | [Документация](docs/ru/README.md) |

## Об ИИ

- **В моде нет ИИ-модели, и он не обращается ни к какому ИИ-сервису.** Разумы хоста ведущего работают под вашей
  учётной записью Anthropic, а любой другой агент — приложение, которое вы запускаете под своей учётной записью у его
  создателя (Anthropic, OpenAI или модель на вашем компьютере); расход и условия использования — ваши.
- **То, что читает агент, уходит к поставщику его модели.** Агент может читать мир, имена игроков, UUID, координаты и
  инвентари, публичный чат, команды, которые набирают игроки, и сообщения `/gm`; личные сообщения между игроками до него
  не доходят, если только их не прочитает [программа на клиенте игрока](docs/ru/features/client-programs.md). При первом
  входе сервер сообщает игроку, что ИИ-ведущий читает общий чат и на что он отвечает
  ([Приватность](docs/ru/admin/privacy.md)).
- **Боты помечены** `[bot]`, если вы не открыли право `almighty.bots.disguise` (по умолчанию оно только ваше); тогда
  входящим игрокам об этом говорят, а у бота всё равно свой UUID, и он уступает имя, когда заходит его владелец.
- **Сам Almighty ни к чему в интернете не обращается**, кроме публичного описания приложения при входе, запроса скина
  у Mojang для бота со скином игрока и, с голосом, ElevenLabs (одноразовый токен по вашему ключу; клиенты игроков
  передают туда речь). Телеметрии нет ([приватность](docs/ru/admin/privacy.md)).

## Помощь

[Где получить помощь](SUPPORT.md) (на английском) · [Если что-то не работает](docs/ru/help/troubleshooting.md) ·
[Частые вопросы](docs/ru/help/faq.md) ·
[Сообщить об ошибке](https://github.com/zentixua/almighty/issues/new?template=bug.yml) ·
[Безопасность](SECURITY.md) (на английском)

## Участие

Сборка, тесты, пулл-реквесты, правила документации (на английском): [CONTRIBUTING.md](CONTRIBUTING.md) ·
[Правила поведения](CODE_OF_CONDUCT.md)

## Автор

Я автор и дизайнер Almighty. Концепция (ИИ с абсолютной властью над игрой и владелец, который решает, какая её часть
применяется), принципы, на которых мод построен, устройство прав и направление архитектуры мои. Я играю с ним с друзьями
на своём сервере и решаю, что войдёт в каждую версию. Мод разрабатывается с помощью ИИ: код и тексты пишутся в Claude
Code под моим руководством.

ZentixUA

## Лицензия

[GPL-3.0-only](LICENSE). Внутри: Groovy 4 (Apache-2.0); в jar для Fabric — NightConfig (LGPL-3.0).
Дорогу боты находят с помощью ядра ходьбы [Baritone](https://github.com/cabaletta/baritone) — авторы leijurv, Brady и
участники проекта (LGPL-3.0, с изменениями: [NOTICE](NOTICE.md)).
