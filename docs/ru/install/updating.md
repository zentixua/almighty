# Обновление Almighty

[English](../../install/updating.md) · Русский

Как перевести сервер на новый выпуск Almighty: мод, хост ведущего, плагин и клиенты игроков.

## Перед обновлением

- Прочитайте заметки к выпуску на [странице выпусков](https://github.com/zentixua/almighty/releases), сначала их часть
  «Перед обновлением». Альфы и беты помечены там как Pre-release и никогда не показываются как Latest: берите самую
  новую версию вверху. До 1.0.0 выпуск может изменить файл без переноса старых данных; заметки говорят, что делать.
- Сохраните копию мира, `config/almighty/` ([файлы](../reference/files.md)) и `host.toml` хоста ведущего.
- С 1.0.0-alpha.6 и старше: при остановленном сервере перенесите всё, кроме `world/`, `games/` и `rights/`, из
  `<world>/almighty/files/` в `config/almighty/files/`, а то же самое из `<world>/almighty/files.meta/` — в
  `config/almighty/files.meta/`: навыки, памятки и память ведущего теперь читаются только оттуда, а `files.meta/`
  сохраняет личные файлы личными. Затем удалите `<world>/almighty/changes/files/`: там старые копии этих текстов, до
  которых стирание больше не дотягивается. Изменения файлов, сделанные до обновления, после этого откатываются по одному
  файлу («верни прежнюю версию»), а не вместе со своим изменением. Пока старые файлы лежат в папке открытого мира, лог
  сервера называет её при каждом запуске, а ведущему сообщают, что они не читаются.
- Если карт несколько, сначала перенесите файлы той, на которой играете чаще всего, затем каждой из остальных. Если
  файл с одним и тем же путём есть у обеих (`memory/alex/likes.md`), не перезаписывайте: дайте второму другое имя
  вместе со всем, что к нему относится, или удалите его, если он не нужен. Для `likes.md` это `likes.md` и папка
  `likes.history/` в `files/`, а в `files.meta/` — `likes.md.json` и папка `likes.md.history/`: они становятся
  `likes-map2.md`, `likes-map2.history/`, `likes-map2.md.json` и `likes-map2.md.history/`. Объединить их ведущий может
  позже. То, что осталось в папке карты, не читается, и стирание до него не дотягивается.
- С 1.0.0-alpha.6 и старше: откатите до обновления всё, что ещё может понадобиться откатить. Первый запуск новой
  версии удаляет старые записи откатов мира, и `undo` после этого достаёт только до сделанного позже. Сам мир, всё
  построенное и журнал аудита остаются.
- Обновляйте мод и хост ведущего вместе: хост должен быть из того же выпуска, что и мод. Сначала остановите хост
  (шаг 1 ниже), обновите мод, затем закончите с хостом. С 1.0.0-alpha.4 и старше хост один раз переносят
  ([ниже](#перенесите-хост-ведущего-с-100-alpha4)).

## Обновите мод

Остановите сервер, замените jar в `mods/` на `almighty-<версия>+<minecraft>-<загрузчик>.jar` нового выпуска для той же
версии Minecraft и того же загрузчика (старый jar удалите: два jar Almighty не загрузятся) и запустите сервер. Ваши
настройки, политика, агенты и данные мира сохранятся. В одиночной игре сделайте то же в папке `mods/` экземпляра игры.

## Обновите хост ведущего

Если вы запускаете его одной командой: остановите его (Ctrl+C) и выполните команду с новой версией, её выводит
`/almighty minds`. Ваши ответы и сессии разумов останутся. Если он работает службой:

1. Остановите хост: `systemctl stop almighty-gm-host`.
2. Поставьте новый пакет поверх старого в ту же папку; `host.toml` и `host.env` останутся:

   ```sh
   cd /srv/almighty-gm-host && rm almighty-gm-host-*.tgz
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<версия>.tgz
   ```

   С клоном выполните в `/srv/almighty/mcp/gm/host`: `git checkout -- package-lock.json && git fetch origin tag
   v<версия>`, затем `git checkout v<версия> && rm -rf dist && npm ci && npm run build`.
3. Сравните свой `host.toml` с заметками к выпуску и [настройками хоста ведущего](../reference/gm-host.md). Настройка,
   которой хост больше не знает, запуску не мешает: при старте он называет её, а для убранной выпуском — и то, что
   действует вместо неё.
4. Если выпуск изменил или добавил юниты systemd (`almighty-gm-host*.service`, `almighty-gm-host-update.timer`; это
   сказано в заметках), снова скопируйте их оттуда в `/etc/systemd/system/`, проверьте в них пути, как на
   [странице установки](gm-host.md#запуск-службой), и выполните `systemctl daemon-reload`. Чтобы хост сам
   держал Claude Code свежим, включите таймер обновления
   ([Держите Claude Code свежим](gm-host.md#держите-claude-code-свежим)).
5. Запустите хост: `systemctl start almighty-gm-host`. Если он не остаётся запущенным,
   `journalctl -u almighty-gm-host -n 20` скажет почему. Сервер вернёт ему каждую реплику без ответа, и каждый разум
   продолжит свою сессию; `/almighty minds` в консоли сервера говорит `host connected`.

## Перенесите хост ведущего с 1.0.0-alpha.4

До 1.0.0-alpha.4 включительно хост был архивом, распакованным в `/srv/almighty`; теперь это пакет npm в своей папке.
Кроме того, в его юните были три настройки, из-за которых разумы не получали [коробок](gm-host.md#коробки). Имена
юнитов, `/etc/almighty` и состояние в `/var/lib/almighty-gm-host` остаются, поэтому каждый разум продолжит свою сессию.
От root, когда сервер уже на новом моде:

```sh
systemctl stop almighty-gm-host almighty-gm-host-update.timer
mkdir -p /srv/almighty-gm-host && cd /srv/almighty-gm-host
curl -fLO https://github.com/zentixua/almighty/releases/download/v<версия>/almighty-gm-host-<версия>.tgz
npm install --prefix . --ignore-scripts ./almighty-gm-host-<версия>.tgz
cd /etc/systemd/system
sed -i -e 's#/srv/almighty/mcp/gm/host/dist/#/srv/almighty-gm-host/node_modules/almighty-gm-host/dist/#' \
  -e 's#/srv/almighty/mcp/gm/host#/srv/almighty-gm-host#' almighty-gm-host.service almighty-gm-host-update.service
sed -i -E '/^Protect(KernelTunables|KernelLogs|Hostname)=/d' almighty-gm-host.service
grep -rn '^[^#]*/srv/almighty/' almighty-gm-host*.service* /etc/almighty/host.toml
```

Первая строка `sed` меняет только пути, вторая удаляет три настройки, поэтому ваши правки в юнитах сохранятся. Строка
`grep` не должна ничего вывести: всё, что она выводит, ещё называет старую папку, поэтому сначала исправьте или удалите
это (`plugin_dir` в `host.toml` удалите). Затем:

```sh
systemctl daemon-reload
systemctl start almighty-gm-host almighty-gm-host-update.timer
sleep 10
journalctl _SYSTEMD_INVOCATION_ID=$(systemctl show -p InvocationID --value almighty-gm-host) -o cat | grep -i box
```

Последняя строка должна вывести `each mind runs in a box of its own`. `NO BOXES` называет, чего ещё не хватает
([Коробки](gm-host.md#коробки)); ведущий тем временем работает и без них. Если таймера обновления у вас нет, уберите из
этих строк оба его юнита.

Когда `/almighty minds` в консоли сервера пишет `host connected`, удалите старую папку: `rm -r /srv/almighty` (сначала
посмотрите, нет ли там чего-то вашего). Хосту, который вы запускаете сами, нужны только новый пакет и его `host.toml`:
его состояние тоже лежит вне старой папки.

## Обновите плагин

Хост ведущего носит свою копию плагина, и она обновляется вместе с ним. Для приложений, которые вы подключаете сами:
плагин Almighty приходит из каталога плагинов репозитория. В Claude Code выполните
`claude plugin marketplace update almighty && claude plugin update almighty@almighty`, затем перезапустите сессии.
В других приложениях переустановите его так же, как ставили
([плагин](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md), на английском).

## Клиенты игроков

Игроки, у которых стоит jar ради голоса или программ на клиенте, заменяют его в папке `mods/` своего клиента на jar
нового выпуска для своей версии Minecraft и загрузчика. Игрокам без него ничего делать не нужно.

Смотрите также: [Установка хоста ведущего](gm-host.md) · [Список изменений](../releases/README.md)
