same('a setting is back', game.setting('fov'), before.fov);
same('a switch is back', game.setting('bobView'), before.bob);
same('a field is back', mc.options.smoothCamera, before.camera);
check('a field written twice is back at its first value', !['one', 'two'].includes(mc.options.lastMpIp), mc.options.lastMpIp);
same('a setting changed without the helper is back', mc.options.sensitivity().get(), before.mouse);
same('a list of settings is back', mc.options.resourcePacks.size(), before.packs);
same('the language is back', mc.options.languageCode, before.language);
