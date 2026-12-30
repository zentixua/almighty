same('a setting is back', game.setting('fov'), before.fov);
same('a switch is back', game.setting('bobView'), before.bob);
same('a field is back', mc.options.smoothCamera, before.sensitivity);
check('a field written twice is back at its first value', !['one', 'two'].includes(mc.options.lastMpIp), mc.options.lastMpIp);
