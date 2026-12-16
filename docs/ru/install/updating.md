# Обновление Almighty

[English](../../install/updating.md) · Русский

Как перевести сервер на новый выпуск Almighty: мод, хост ведущего, плагин и клиенты игроков.

## Перед обновлением

- Прочитайте заметки к выпуску на [странице выпусков](https://github.com/zentixua/almighty/releases), сначала их часть
  «Перед обновлением». Альфы и беты помечены там как Pre-release и никогда не показываются как Latest: берите самую
  новую версию вверху. До 1.0.0 выпуск может изменить файл без переноса старых данных; заметки говорят, что делать.
- Сохраните копию мира, `config/almighty/` ([файлы](../reference/files.md)) и `host.toml` хоста ведущего.
- Обновляйте мод и хост ведущего вместе: хост должен быть из того же выпуска, что и мод. Сначала остановите хост
  (шаг 1 ниже), обновите мод, затем закончите с хостом.

## Обновите мод

Остановите сервер, замените jar в `mods/` на `almighty-<версия>+<minecraft>-<загрузчик>.jar` нового выпуска для той же
версии Minecraft и того же загрузчика (старый jar удалите: два jar Almighty не загрузятся) и запустите сервер. Ваши
настройки, политика, агенты и данные мира сохранятся. В одиночной игре сделайте то же в папке `mods/` экземпляра игры.

## Обновите хост ведущего

1. Остановите хост: `systemctl stop almighty-gm-host`.
2. С файлом выпуска удалите старую сборку и распакуйте новый `almighty-gm-host-<версия>.tar.gz` так же, как при
   установке, затем поставьте его пакеты:

   ```sh
   rm -rf /srv/almighty/mcp/gm/host/dist /srv/almighty/plugin/almighty
   tar -xzf almighty-gm-host-<версия>.tar.gz -C /srv/almighty --strip-components=1
   cd /srv/almighty/mcp/gm/host && npm ci --omit=dev
   ```

   Ваши `host.toml` и `host.env` останутся: в архиве есть только `host.example.toml`. С клоном выполните в
   `/srv/almighty/mcp/gm/host`: `git checkout -- package-lock.json && git fetch origin tag v<версия>`, затем
   `git checkout v<версия> && rm -rf dist && npm ci && npm run build`.
3. Сравните свой `host.toml` с новым `host.example.toml` и заметками к выпуску. Хост отказывается запускаться с
   настройкой, которой не знает (`unknown setting "…"`), поэтому удалите те, что выпуск убрал
   ([настройки хоста ведущего](../reference/gm-host.md)).
4. Если выпуск изменил или добавил юниты systemd (`almighty-gm-host*.service`, `almighty-gm-host-update.timer`; это
   сказано в заметках), снова скопируйте их в `/etc/systemd/system/`, проверьте в них пути, как на
   [странице установки](gm-host.md#запуск-службой), и выполните `systemctl daemon-reload`. Чтобы хост сам
   держал Claude Code свежим, включите таймер обновления
   ([Держите Claude Code свежим](gm-host.md#держите-claude-code-свежим)).
5. Запустите хост: `systemctl start almighty-gm-host`. Если он не остаётся запущенным,
   `journalctl -u almighty-gm-host -n 20` скажет почему. Сервер вернёт ему каждую реплику без ответа, и каждый разум
   продолжит свою сессию; `/almighty minds` в консоли сервера говорит `host connected`.

## Обновите плагин

Хост ведущего носит свою копию плагина, и она обновляется вместе с ним. Для приложений, которые вы подключаете сами:
плагин Almighty приходит из каталога плагинов репозитория. В Claude Code выполните
`claude plugin marketplace update almighty && claude plugin update almighty@almighty`, затем перезапустите сессии.
В других приложениях переустановите его так же, как ставили
([плагин](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md), на английском).

## Клиенты игроков

Игроки с голосом заменяют jar в папке `mods/` своего клиента на jar нового выпуска для своей версии Minecraft и
загрузчика. Игрокам без него ничего делать не нужно.

Смотрите также: [Установка хоста ведущего](gm-host.md) · [Список изменений](../releases/README.md)
