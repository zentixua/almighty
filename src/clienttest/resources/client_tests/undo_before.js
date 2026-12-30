remembered = { gamma: mc.options.gamma().get(), jump: mc.options.keyJump.saveString(), sprint: String(mc.options.keySprint.key), hat: mc.options.isModelPartEnabled('HAT'), fov: game.setting('fov'), bob: game.setting('bobView'), camera: mc.options.smoothCamera, mouse: mc.options.sensitivity().get(), packs: mc.options.resourcePacks.size(), language: mc.options.languageCode };
passed++;
