# LuckPerms

[English](../../admin/luckperms.md) · Русский

Как выдавать узлы прав, квоты и роли Almighty игрокам и группам через LuckPerms. Без плагина прав всё решает
[лестница ролей](permissions.md#роли).

Если стоит LuckPerms, эти узлы для игроков решает он, например
`/lp group default permission set almighty.build false`. На Fabric Almighty обращается к LuckPerms через
fabric-permissions-api, который даёт сам LuckPerms. Непроверенный игрок остаётся гостем, что бы ни выдал плагин.

- **Квоты на игрока:** целочисленные мета-значения `almighty.quota.build_blocks`, `almighty.quota.give_items` и
  `almighty.quota.summons` задают часовые нормы одного проверенного игрока в игре вместо `[quotas]`, например
  `/lp user Alex meta set almighty.quota.build_blocks 200000`.
- **Права внутри одной зоны (NeoForge):** узел, выданный в контексте `almighty:zone=<зона>`, действует только внутри
  этой зоны из `policy.toml`, например `/lp user Alex permission set almighty.build true almighty:zone=arena`:
  просьба сверх прав Alex тогда выполняется, если целиком лежит внутри арены. В API прав Fabric контекстов нет.
- **Роли, уровни и виды действий (миры на профиле):** мета-значение `almighty.role` (guest, member, builder или admin;
  никогда не owner) — роль проверенного игрока вместо пресета и `/almighty role`, а `almighty.max_level` (от 0 до 3) —
  уровень, на котором выполняются его просьбы. Каждый вид действия — узел `almighty.kind.<вид>`
  (`almighty.kind.others.harm`, `almighty.kind.world.explosive` …): значение, заданное в плагине, важнее профиля, и
  `false` тоже; не заданное — решает профиль. Например `/lp group builders meta set almighty.role builder` и
  `/lp group default permission set almighty.kind.others.give false`. Ничто здесь не снимает список запретов и
  ограничения содержимого и не выходит за потолок агента. Первый `status` агента показывает такие строки в
  `connection.permission_setup` и называет FTB Ranks, если он стоит (он решает, какие команды игрок может вводить, а
  просьба выполняется как собственная команда игрока).

## NeoForge 26.4.1

На NeoForge для Minecraft 26.4.1 LuckPerms с Almighty пока не работает. NeoForge изменил свой API прав в
26.4.1.4-beta, а LuckPerms до 5.5.96 включительно собран под старый. Если он стоит, у каждого игрока в игре, кроме
владельцев, только права гостя у ведущего, что бы ни давали плагин, пресет или `/almighty role`, и в логе об этом одна
запись. Не ставьте LuckPerms там или берите Fabric, пока у LuckPerms не выйдет сборка под новый API.

## Без плагина прав

Без плагина прав роли берутся из лестницы выше и из `/almighty role`.

Смотрите также: [Узлы прав](../reference/permission-nodes.md) · [Как устроены права](permissions.md)
