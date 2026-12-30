await new Promise((yes) => setTimeout(yes, 3000));
check('the client goes on', mc.player.tickCount > 0 && mc.getFps() >= 0);
same('nothing keeps running for a program that ended', [game.setting('fov') !== 0.3], [true]);
