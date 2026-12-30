# Установка хоста ведущего

[English](../../install/gm-host.md) · Русский

Хост ведущего запускает разумы ведущего: по сессии Claude Code на каждого игрока, который с ним говорит, и на каждую
игру, поэтому игроки получают ответы параллельно. Здесь он запускается для сервера, на котором уже работает Almighty
(сначала [поставьте мод](server.md)). Что такое разумы и как к ним доходят реплики: [Режим
ведущего](../features/game-master.md).

## Запустите одной командой

1. На машине сервера поставьте [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated --> или
   новее (Linux, Windows или macOS). Сервер должен хотя бы раз запуститься с Almighty.
2. В терминале, в папке сервера, выполните команду ниже с версией вашего мода. `/almighty minds` в консоли сервера
   выводит её готовой:

   ```sh
   npx -y --allow-remote=root https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz
   ```

   В первый раз она скачает около 210 МБ. Если PowerShell отказывается запускать скрипты, пишите `npx.cmd` вместо `npx`.
3. Ответьте на два вопроса: чем платить за модель и сколько долларов ведущий может потратить за час (предлагается 5).
   На первый введите ключ Claude API ([создать](https://platform.claude.com/settings/keys)) или нажмите Enter, чтобы
   взять вход самого Claude Code на этой машине, например подписку ([Доступ к Claude](#доступ-к-claude)). Хост сохранит
   ответы только для вашего пользователя, в папке `.almighty-gm-host` в домашней папке, и запустится.
4. Когда он напишет `connected to the server`, всё работает: напишите в игре `/gm привет`, и ведущий ответит в чате.
   `/almighty minds` в консоли сервера пишет `host connected`.

Ведущий отвечает, пока открыто это окно; Ctrl+C останавливает его. Та же команда запускает его снова без вопросов.
Чтобы на Linux он работал постоянно, [запустите его службой](#запуск-службой).

- **Сервер на другой машине.** Выполните команду в любой папке: она спросит ещё адрес моста и токен (файл сервера
  `config/almighty/token`). Сначала откройте туннель
  ([Хостинг](../admin/hosting.md#хост-ведущего-на-другой-машине)).
- **Второй сервер на той же машине.** Сохранённые настройки относятся к одному серверу; в папке другого команда
  остановится и скажет об этом. Дайте второму свой [`host.toml`](../reference/gm-host.md#hosttoml) со своим `state_dir`:
  добавьте `--config <файл>`.
- **Чтобы изменить ответ,** поправьте `host.toml` или `host.env` в `.almighty-gm-host` или удалите эту папку, и вопросы
  зададут снова.

## Коробки

На Linux каждый разум работает в своей коробке: его Claude Code со всеми инструментами видит только своё рабочее
место, а мост — его единственный путь в игру ([собственные инструменты
приложения](../admin/safety.md#собственные-инструменты-приложения)). Коробкам нужны обычный пользователь (не root),
ключ API или токен ([Доступ к Claude](#доступ-к-claude)) и три программы:

```sh
sudo apt install bubblewrap socat ripgrep    # Debian и Ubuntu
```

На Ubuntu 23.10 и новее нужно ещё разрешить bubblewrap создавать пространства имён пользователей. Этот профиль
[дан в документации Claude Code](https://code.claude.com/docs/en/sandbox-troubleshooting) (на английском):

```sh
sudo tee /etc/apparmor.d/bwrap > /dev/null <<'EOF'
abi <abi/4.0>,
include <tunables/global>

profile bwrap /usr/bin/bwrap flags=(unconfined) {
  userns,
  include if exists <local/bwrap>
}
EOF
sudo systemctl reload apparmor
```

Если есть файл `/etc/apparmor.d/bwrap-userns-restrict`, отключите и этот профиль. У него то же имя, `bwrap`, поэтому он
может занять место профиля выше, а с ним не запустится ни одна коробка:

```sh
sudo ln -sf /etc/apparmor.d/bwrap-userns-restrict /etc/apparmor.d/disable/
sudo apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict
sudo systemctl reload apparmor
```

В других системах, где пространства имён пользователей запрещены: `sysctl -w kernel.unprivileged_userns_clone=1`. Без
root: `apt-get download bubblewrap socat ripgrep`, затем `dpkg -x <файл>.deb ~/.local/pkg` для каждого и ссылки из
`~/.local/pkg/usr/bin/{bwrap,socat,rg}` в `~/.local/bin`.

Без коробок, как на Windows и macOS, хост говорит об этом при запуске и называет причину, а разумам остаётся мост: они
видят мир, строят, запускают правила и ботов, но без своей командной строки, файлов и веб-страниц. (`isolation =
"none"` в `host.toml` даёт разумам, в правах которых есть `engine`, полный набор инструментов без коробки, с доступом
этого пользователя к машине.)

## Доступ к Claude

Чем платить, выбираете вы. Первый запуск принимает ключ API; если вместо него нажать Enter, хост назовёт вход, который
Claude Code нашёл на этой машине (`claude auth login`), и возьмёт его, но без коробок. Чтобы коробки были и с подпиской,
задайте `CLAUDE_CODE_OAUTH_TOKEN` (ниже) до запуска хоста. Доступ, который уже есть в окружении, берётся без вопроса,
но не сохраняется: задавайте его при каждом запуске.

Разумы — это процессы Claude Code, и они входят ровно так же, как Claude Code для пользователя, от имени которого
работает хост. В порядке Claude Code: облачный поставщик (`CLAUDE_CODE_USE_BEDROCK=1` …), токен шлюза
(`ANTHROPIC_AUTH_TOKEN`), ключ API (`ANTHROPIC_API_KEY`, кредиты Claude Console), токен подписки
(`CLAUDE_CODE_OAUTH_TOKEN` из `claude setup-token`), затем `claude auth login` этого пользователя. С токеном из
`claude setup-token` разумы работают на Sonnet, если не написать `model = "opus"` в `[claude_code]`
([Модели](../reference/gm-host.md#модели)). Разумам в коробках нужен доступ, который хост может добавить за них:
`ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` или `CLAUDE_CODE_OAUTH_TOKEN` (ни одна коробка его не получает). Первая
строка лога хоста говорит, какой из них действует, но не показывает сам секрет. Что выбрать: [Кто
платит](../admin/costs.md#выберите-чем-платить-за-модель).

## Запуск службой

На Linux с systemd хост запускается вместе с машиной, от своего пользователя, которому недоступны файлы сервера. От
root:

1. Поставьте пакет в отдельную папку:

   ```sh
   mkdir -p /srv/almighty-gm-host /etc/almighty && cd /srv/almighty-gm-host
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<версия>.tgz
   cp node_modules/almighty-gm-host/host.example.toml /etc/almighty/host.toml
   cp node_modules/almighty-gm-host/*.service node_modules/almighty-gm-host/*.timer /etc/systemd/system/
   ```

2. В `/etc/almighty/host.toml` задайте `budget_usd_per_hour` ([все ключи](../reference/gm-host.md)). Доступ к Claude
   положите в `/etc/almighty/host.env` (`ANTHROPIC_API_KEY=…` или `CLAUDE_CODE_OAUTH_TOKEN=…`), права 600; у юнита нет
   своего `claude auth login`.
3. В `/etc/systemd/system/almighty-gm-host.service` проверьте `LoadCredential` (файл сервера `config/almighty/token`),
   `InaccessiblePaths` (папка сервера), `CPUAffinity` (ядра, которые не занимает сервер) и пределы памяти.
4. Остановите хост, который запускали сами (на сервер нужен один хост), и выполните
   `systemctl daemon-reload && systemctl enable --now almighty-gm-host`.

`journalctl -u almighty-gm-host` пишет `each mind runs in a box of its own` или `NO BOXES` с причиной.

Чтобы собрать хост самому, клонируйте метку выпуска, а не `main` (там описан и работает следующий выпуск), в
`/srv/almighty`; в `/srv/almighty/mcp/gm/host` выполните `npm ci && npm run build` и запускайте там
`node dist/src/main.js`.

## Держите Claude Code свежим

Разумы работают на Claude Code из пакета Agent SDK хоста. Под systemd `almighty-gm-host-update.timer`, который вы
скопировали вместе с юнитом, обновляет его раз в день и перезапускает хост, только когда поставилось что-то новое;
каждый разум продолжает с того же места. Включите его: `systemctl enable --now almighty-gm-host-update.timer`; его
последний запуск: `journalctl -u almighty-gm-host-update`. Хост принимает любой выпуск SDK `0.3`; `0.4` приходит с
выпуском Almighty.

Без systemd свежий Claude Code приходит с новым выпуском Almighty.

## Проверьте, что всё работает

`/almighty minds` в консоли сервера пишет `host connected`. Первая реплика игрока через `/gm` открывает его
разума-компаньона, и тот отвечает в чате. Если у разумов нет коробок, `/almighty minds` называет причину и как её
исправить. Чтобы проверить всё без вызова модели, добавьте к команде `--check`.

Дальше: [подберите машину](../admin/performance.md#размер-машины) и [задайте бюджет](../admin/costs.md#задайте-бюджет).
