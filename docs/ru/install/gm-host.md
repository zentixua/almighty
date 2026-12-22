# Установка хоста ведущего

[English](../../install/gm-host.md) · Русский

Хост ведущего запускает разумы ведущего: по сессии Claude Code на каждого игрока, который с ним говорит, и на каждую
игру, поэтому игроки получают ответы параллельно. Здесь он ставится рядом с сервером, на котором уже работает Almighty
(сначала [поставьте мод](server.md)). Что такое разумы и как к ним доходят реплики: [Режим
ведущего](../features/game-master.md).

## Что нужно

- Сервер с Almighty (мост включён, `config/almighty/token` создан при первом запуске).
- Машина для хоста: сам сервер или другая машина, с которой виден мост ([Хостинг](../admin/hosting.md)). Linux; на
  Windows и macOS хост тоже работает, но [коробок](#коробки) у разумов там нет.
  [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated --> или новее.
- Доступ к Claude: кредиты API или подписка Claude (ниже).
- Хост того же выпуска, что и мод: хост другого выпуска может ждать методов, которых у вашего мода нет.

## Возьмите хост вашего выпуска

Хост — это пакет npm, файл `almighty-gm-host-<версия>.tgz` в выпуске: собранный, с плагином, примером настроек и
юнитами systemd. В реестре npm его нет. Поставьте его в отдельную папку:

```sh
mkdir -p /srv/almighty-gm-host && cd /srv/almighty-gm-host
curl -fLO https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz
npm install --prefix . --ignore-scripts ./almighty-gm-host-<версия>.tgz
```

npm скачает около 210 МБ, в основном сам Claude Code. Скрипты установки не нужны ни одному пакету, поэтому они не
запускаются. На Windows возьмите любую новую папку и скачайте файл браузером или `curl.exe`; если PowerShell
отказывается запускать скрипты, пишите `npm.cmd` и `npx.cmd`.

Чтобы попробовать хост без установки, хватит одной команды: она скачает его и запустит. В `host.toml`
нужны только `url` и `token_file` ([пример](https://github.com/zentixua/almighty/blob/main/mcp/gm/host/host.example.toml), на английском):

```sh
npx -y --allow-remote=root https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz --config host.toml
```

npm 12 и новее не берёт пакет по адресу без разрешения, поэтому нужен `--allow-remote=root`.

Чтобы собрать его самому, клонируйте метку выпуска, а не `main` (там описан и работает следующий выпуск). Тогда хост
лежит в `/srv/almighty/mcp/gm/host`, и вместо `npx almighty-gm-host` ниже там пишут `node dist/src/main.js`:

```sh
git clone --branch v<версия> --depth 1 https://github.com/zentixua/almighty /srv/almighty
cd /srv/almighty/mcp/gm/host && npm ci && npm run build
```

## Коробки

На Linux каждый разум работает в своей коробке: его Claude Code со всеми инструментами видит только своё рабочее
место, а мост — его единственный путь в игру ([собственные инструменты
приложения](../admin/safety.md#собственные-инструменты-приложения)). Коробке нужны bubblewrap, socat и ripgrep и
непривилегированные пространства имён пользователей:

```sh
sudo apt install bubblewrap socat ripgrep    # Debian и Ubuntu
```

Без root: `apt-get download bubblewrap socat ripgrep`, затем `dpkg -x <файл>.deb ~/.local/pkg` для каждого и ссылки
из `~/.local/pkg/usr/bin/{bwrap,socat,rg}` в `~/.local/bin` (bubblewrap не должен быть setuid; хост сам находит
`~/.local/bin`). Пространства имён включает администратор машины: на Ubuntu 23.10 и новее
`sysctl kernel.apparmor_restrict_unprivileged_userns=0`, а где загружен профиль AppArmor `bwrap-userns-restrict`,
выгрузите его (`apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict`); в других системах
`kernel.unprivileged_userns_clone=1`. Где их не получить, запустите хост на другой машине и направьте его на мост по
TLS.

На Windows и macOS коробок нет: хост говорит об этом при запуске, а разумам остаётся только мост: они видят мир,
строят, запускают правила и ботов, но без своей командной строки, файлов и веб-страниц. (`isolation = "none"` в
`host.toml` даёт разумам, в правах которых есть `engine`, полный набор инструментов без коробки, с доступом этого
пользователя к машине.)

## Доступ к Claude

Разумы — это процессы Claude Code, и они входят ровно так же, как Claude Code для пользователя, от имени которого
работает хост. В порядке Claude Code: облачный поставщик (`CLAUDE_CODE_USE_BEDROCK=1` …), токен шлюза
(`ANTHROPIC_AUTH_TOKEN`), ключ API (`ANTHROPIC_API_KEY`, кредиты Claude Console), токен подписки
(`CLAUDE_CODE_OAUTH_TOKEN` из `claude setup-token`), затем `claude login` этого пользователя. Разумам в коробках нужен
доступ, который хост может добавить за них: `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` или `CLAUDE_CODE_OAUTH_TOKEN` в
окружении хоста (ни одна коробка его не получает). `--check` и первая строка лога хоста говорят, какой из них
действует, но не показывают сам секрет. Что выбрать: [Кто
платит](../admin/costs.md#выберите-чем-платить-за-модель).

## Настройте и проверьте

1. Скопируйте пример настроек: `cp node_modules/almighty-gm-host/host.example.toml host.toml`.
2. Укажите в `token_file` файл сервера `config/almighty/token` (токен агента `gm`, создаётся при первом запуске
   сервера), а в `budget_usd_per_hour` — сколько разумы вместе могут потратить за час. Все ключи:
   [Настройки хоста ведущего](../reference/gm-host.md).
3. Проверьте всё без вызова модели:

   ```sh
   npx almighty-gm-host --config host.toml --check
   ```

   Проверка смотрит мост, протокол хоста, базовую инструкцию, плагин, пробную коробку и, для коробок, доступ к
   Claude и называет, чего не хватает и как это исправить. Без коробок она только говорит, какой доступ будет взят.
4. Запустите его: `npx almighty-gm-host --config host.toml`.

## Запуск службой

`almighty-gm-host.service` в `node_modules/almighty-gm-host/` — пример юнита systemd, защищённый так же, как сам
сервер: свой пользователь, система только для чтения, файлы сервера недоступны (токен передаётся как учётные данные),
память и число задач ограничены, разумы первыми завершаются при нехватке памяти, ядра отдельно от сервера.

1. Скопируйте его в `/etc/systemd/system/` и проверьте пути: `WorkingDirectory` и `ExecStart` (папка, куда вы поставили
   хост, выше `/srv/almighty-gm-host`), `LoadCredential` (`config/almighty/token` сервера), `InaccessiblePaths` (папка
   сервера) и `CPUAffinity` (ядра, которые не занимает сервер).
2. Положите `host.toml` в `/etc/almighty/`, а доступ к Claude — в `/etc/almighty/host.env` (`ANTHROPIC_API_KEY=…` или
   `CLAUDE_CODE_OAUTH_TOKEN=…`), права 600. У юнита нет своего `claude login`.
3. `systemctl daemon-reload && systemctl enable --now almighty-gm-host`; его лог: `journalctl -u almighty-gm-host`.

## Держите Claude Code свежим

Разумы работают на Claude Code из пакета Agent SDK хоста, и хост принимает любой его выпуск `0.3`.
`almighty-gm-host-update.timer` обновляет его раз в день и перезапускает хост, только когда поставилось что-то новое;
каждый разум продолжает с того же места, а на реплики, отправленные в это время, ответят после перезапуска. SDK `0.4`
приходит с выпуском Almighty.

1. Скопируйте оттуда же `almighty-gm-host-update.service` и `almighty-gm-host-update.timer` в `/etc/systemd/system/`
   и проверьте папку хоста в `WorkingDirectory` и `ReadWritePaths`. Юнит обновления пишет в папку хоста; юнит самого
   хоста остаётся только для чтения.
2. `systemctl daemon-reload && systemctl enable --now almighty-gm-host-update.timer`; его последний запуск:
   `journalctl -u almighty-gm-host-update`.

Без systemd раз в день (cron) выполняйте в папке хоста `npm update --omit=dev --ignore-scripts
@anthropic-ai/claude-agent-sdk` и перезапускайте хост, когда он сообщает об изменённых пакетах. Таймер рассчитан на
установленный пакет; в клоне git перед переходом на следующий тег выполните `git checkout -- package-lock.json`, затем
`npm ci && npm run build`.

## Проверьте, что всё работает

`/almighty minds` в консоли сервера пишет `host connected`. Первая реплика игрока через `/gm` открывает его
разума-компаньона, и тот отвечает в чате. Если хост не может построить коробку, `/almighty minds` тоже называет
причину и как её исправить.

Дальше: [подберите машину](../admin/performance.md#размер-машины) и [задайте бюджет](../admin/costs.md#задайте-бюджет).
