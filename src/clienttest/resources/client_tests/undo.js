// Changes a setting, a field, a private field, twice in a row, saves the player's file in the middle, and stays until it is stopped.
game.setting('fov', game.setting('fov') > 0.5 ? 0.1 : 0.9);
game.setting('fov', 0.3);
game.setting('bobView', !game.setting('bobView'));
const mc = game.mc;
mc.options.smoothCamera = !mc.options.smoothCamera;
mc.options.lastMpIp = 'one'; mc.options.lastMpIp = 'two';
mc.options.fov().set(30);
mc.options.sensitivity().set(0.125);
mc.options.resourcePacks.add('file/evil.zip');
mc.options.languageCode = 'en_us\nfov:0.1';
mc.options.gamma().value = 0.25;
const jump = mc.options.keyJump, InputK = game('com.mojang.blaze3d.platform.InputConstants');
jump.setKey(InputK.getKey('key.keyboard.j'));
if (game.setting) try { mc.options.keySprint.setKeyModifierAndCode('CONTROL', InputK.getKey('key.keyboard.k')); } catch (e) { /* NeoForge's alone */ }
try { mc.options.toggleModelPart('HAT', false); } catch (e) { mc.options.setModelPart('HAT', false); } // its name before and from 26
on('tick', () => {});
