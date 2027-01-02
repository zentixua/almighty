# Хост как служба

[English](../../install/service.md) · Русский

Запустите хост ведущего под отдельным пользователем Linux, которому недоступны файлы сервера: его запускает systemd, а
не мод. Для владельцев, которым нужно такое разделение; всем остальным подходит [команда](README.md#команда).

Нужны root, [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated --> или новее и мод,
работающий на сервере.

1. Поставьте пакет в отдельную папку, с версией вашего мода:

   ```sh
   mkdir -p /srv/almighty-gm-host /etc/almighty && cd /srv/almighty-gm-host
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
   cp node_modules/almighty-gm-host/host.example.toml /etc/almighty/host.toml
   cp node_modules/almighty-gm-host/*.service node_modules/almighty-gm-host/*.timer /etc/systemd/system/
   ```

2. Запишите `ANTHROPIC_API_KEY=…` или `CLAUDE_CODE_OAUTH_TOKEN=…` от `claude setup-token` в `/etc/almighty/host.env`,
   права 600. С ключом задайте `budget_usd_per_hour` в `/etc/almighty/host.toml`; с токеном напишите там
   `model = "opus"` в разделе `[claude_code]`, иначе разумы работают на Sonnet
   ([все ключи](../reference/gm-host.md)).
3. В `/etc/systemd/system/almighty-gm-host.service` проверьте `LoadCredential` (`config/almighty/token` сервера),
   `InaccessiblePaths` (папка сервера), `CPUAffinity` и пределы памяти.
4. Запустите его вместе с таймером, который обновляет его Claude Code:

   ```sh
   systemctl daemon-reload && systemctl enable --now almighty-gm-host almighty-gm-host-update.timer
   ```

`journalctl -u almighty-gm-host` говорит `each mind runs in a box of its own` или `NO BOXES` с причиной и решением.

**Чтобы обновить,** остановите службу, повторите строки `curl` и `npm install` с новой версией и запустите её. Ваши
настройки и сессии разумов остаются. Мод обновляйте тогда же: оба должны быть из одного выпуска.

**Чтобы удалить:**

```sh
systemctl disable --now almighty-gm-host almighty-gm-host-update.timer
rm -r /etc/systemd/system/almighty-gm-host* && systemctl daemon-reload
```

Потом удалите `/srv/almighty-gm-host`, `/etc/almighty` и `/var/lib/almighty-gm-host`.

Смотрите также: [Настройки хоста ведущего](../reference/gm-host.md) · [Хост ведущего](gm-host.md)
