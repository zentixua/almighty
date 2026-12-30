// Changes a setting, a field, a private field, twice in a row, saves the player's file in the middle, and stays until it is stopped.
game.setting('fov', game.setting('fov') > 0.5 ? 0.1 : 0.9);
game.setting('fov', 0.3);
game.setting('bobView', !game.setting('bobView'));
const mc = game.mc;
mc.options.smoothCamera = !mc.options.smoothCamera;
mc.options.lastMpIp = 'one'; mc.options.lastMpIp = 'two';
on('tick', () => {});
