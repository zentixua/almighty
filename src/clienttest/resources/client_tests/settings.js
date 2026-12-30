// Settings of the game and of mods, in a line each.
const names = game.settings();
check('many settings', names.length > 60, names.length);
same('a number', typeof game.setting('fov'), 'number');
const fov = game.setting('fov');
works('set', () => game.setting('fov', fov > 0.5 ? 0.25 : 0.75));
check('changed', Math.abs(game.setting('fov') - fov) > 0.2, [fov, game.setting('fov')]);
works('a whole number where the game has a fraction', () => { game.setting('gamma', 1); game.setting('gamma', 0.5); });
works('a switch', () => { const was = game.setting('bobView'); game.setting('bobView', !was); same('switched', game.setting('bobView'), !was); });
works('a choice by its name', () => { const was = game.setting('particles'); game.setting('particles', 2); check('chosen', String(game.setting('particles')) === '2' || game.setting('particles') !== was); });
refused('what the setting does not take', () => game.setting('fov', 'wide'), /./);
if (NEO) {
  const mod = game.settings('neoforge/').concat(game.settings('almighty/'));
  check('settings of mods', mod.length > 3, mod.length);
  let on, later = [];
  for (const n of mod) {
    if (typeof game.setting(n) !== 'boolean') continue;
    try { game.setting(n, game.setting(n)); on = n; break; } catch (e) { later.push(e.message); }
  }
  check('one that waits for a restart says so', later.every((e) => /restart/.test(e)), later);
  works('a mod\'s switch', () => { const was = game.setting(on); game.setting(on, !was); same('switched ' + on, game.setting(on), !was); });
}
