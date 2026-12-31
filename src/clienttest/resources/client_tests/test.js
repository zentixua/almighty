const failed = [], skipped = []; let passed = 0, remembered;
const absent = /no class |NoSuchMethodException|NoSuchFieldException|NoClassDefFound/;
const text = (v) => { try { return typeof v === 'string' ? v : typeof v === 'function' ? String(v) : JSON.stringify(v) ?? 'nothing'; } catch (e) { return 'an object'; } };
const check = (name, ok, why = '') => { if (ok) passed++; else failed.push(name + (why === '' ? '' : ': ' + text(why).slice(0, 300))); };
const same = (name, v, to) => check(name, JSON.stringify(v) === JSON.stringify(to), text(v) + ' is not ' + text(to));
const works = (name, f) => { try { const r = f(); passed++; return r; } catch (e) { if (absent.test(e.message) && !NEO21) skipped.push(name); else failed.push((name + ': ' + e.message).slice(0, 400)); } };
const refused = (name, f, by) => { try { const r = f(); failed.push(name + ' was let through: ' + text(r).slice(0, 200)); } catch (e) {
  if (/^(TypeError|ReferenceError)/.test(e.name) && !/object of the game/.test(e.message)) failed.push(name + ' is written wrong: ' + e);
  else if (absent.test(e.message) && !by && NEO21) failed.push(name + ' met nothing to refuse: ' + e.message.slice(0, 300));
  else if (absent.test(e.message) && !by) skipped.push(name);
  else if (by && !by.test(e.message)) failed.push(name + ' was refused otherwise: ' + e.message.slice(0, 300));
  else passed++; } };
const gone = /no class|is not the game's|closed/;
const verdict = () => ({ passed, failed, skipped, ...(remembered === undefined ? {} : { remember: remembered }) });
const attempt = (f) => { try { return f(); } catch (e) { return null; } };
const NEO = attempt(() => game('net.neoforged.neoforge.common.NeoForge')) !== null;
const mc = game.mc;
const turn = () => new Promise((ok) => setTimeout(ok, 0));
const NEO21 = NEO && attempt(() => game('net.minecraft.client.input.KeyEvent')) === null;
