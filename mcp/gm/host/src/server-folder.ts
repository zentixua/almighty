// What a Minecraft server's own files say about it: loader and game version, who plays, who owns it.
import fs from 'node:fs';
import path from 'node:path';

export interface ServerFolder {
  dir: string;
  loader?: 'neoforge' | 'fabric';
  game?: string;
  /** What it is instead, when Almighty cannot run on it. */
  other?: string;
  /** `online-mode`. */
  online: boolean;
  whitelist: boolean;
  /** MixAuth, the login mod Almighty knows, is there. */
  loginMod: boolean;
  /** The pack's own updater keeps `mods/` (packwiz-installer's note of what it installed). */
  packwiz: boolean;
  /** Almighty's jars in `mods/`. */
  jars: string[];
  fabricApi: boolean;
  /** Almighty has run here: who may do what is settled. */
  settled: boolean;
  /** The only level 4 operator. */
  operator?: { uuid: string; name: string };
  /** A host of this server's that runs as a systemd service. */
  service?: string;
}

const read = (f: string) => { try { return fs.readFileSync(f, 'utf8'); } catch { return ''; } };
const ls = (d: string) => { try { return fs.readdirSync(d); } catch { return []; } };
const list = (f: string): Record<string, unknown>[] => { try { const v = JSON.parse(read(f)); return Array.isArray(v) ? v : []; } catch { return []; } };
const real = (f: string) => { try { return fs.realpathSync(f); } catch { return path.resolve(f); } };
const newest = (d: string) => ls(d).map(n => ({ n, t: fs.statSync(path.join(d, n)).mtimeMs })).sort((a, b) => b.t - a.t)[0]?.n;

/** 21.1.268 is for 1.21.1, 26.1.2.30 for 26.1.2, 26.3.0.118 for 26.3. */
export function neoforgeGame(version: string): string {
  const [a, b, c] = version.split(/[.-]/);
  const [major, minor, patch] = Number(a) < 26 ? ['1', a, b] : [a, b, c];
  return `${major}.${minor}${patch === '0' ? '' : `.${patch}`}`;
}

/** The server in `dir`, or undefined when none is there. */
export function serverFolder(dir: string, services = '/etc/systemd/system'): ServerFolder | undefined {
  const files = ls(dir), has = (f: string) => fs.existsSync(path.join(dir, f));
  const kind = (): Pick<ServerFolder, 'loader' | 'game' | 'other'> | undefined => {
    // The script that starts it names the version in use; an updated server keeps older ones beside it.
    const starts = ['run.sh', 'run.bat', 'user_jvm_args.txt'].map(f => read(path.join(dir, f))).join('\n');
    const neo = /neoforged\/neoforge\/([\w.-]+)\//.exec(starts)?.[1] ?? newest(path.join(dir, 'libraries/net/neoforged/neoforge'));
    if (neo) return { loader: 'neoforge', game: neoforgeGame(neo) };
    const launcher = files.map(f => /^fabric-server-mc\.([\d.]+)-loader/.exec(f)?.[1]).find(Boolean);
    if (launcher || has('fabric-server-launch.jar') || has('.fabric') || has('libraries/net/fabricmc/fabric-loader')) {
      const game = launcher ?? newest(path.join(dir, 'versions')) ?? ls(path.join(dir, '.fabric/server')).map(f => /^([\d.]+)-server\.jar$/.exec(f)?.[1]).find(Boolean);
      return { loader: 'fabric', game };
    }
    if (has('libraries/net/minecraftforge/forge') || files.some(f => /^forge-.*\.jar$/.test(f))) return { other: 'Forge' };
    if (has('config/paper-global.yml') || has('paper.yml') || files.some(f => /^(paper|purpur|folia)[\w.-]*\.jar$/i.test(f))) return { other: 'Paper' };
    if (has('bukkit.yml') || has('spigot.yml') || files.some(f => /^(spigot|craftbukkit)[\w.-]*\.jar$/i.test(f))) return { other: 'Spigot' };
    if (has('server.properties') || has('eula.txt')) return { other: 'plain Minecraft, without a mod loader' };
    return undefined;
  };
  const what = kind();
  if (!what) return undefined;
  const settings = new Map(read(path.join(dir, 'server.properties')).split(/\r?\n/).map(l => l.split('=', 2).map(s => s.trim()) as [string, string]));
  const mods = ls(path.join(dir, 'mods'));
  const operators = list(path.join(dir, 'ops.json')).filter(o => o.level === 4) as { uuid: string; name: string }[];
  const token = path.join(dir, 'config', 'almighty', 'token');
  return {
    dir, ...what,
    online: settings.get('online-mode') !== 'false',
    whitelist: settings.get('white-list') === 'true',
    loginMod: mods.some(f => /^mixauth.*\.jar$/i.test(f)),
    packwiz: has('packwiz.json'),
    jars: mods.filter(f => /^almighty-\d.*\.jar$/.test(f)),
    fabricApi: mods.some(f => /^fabric-api-.*\.jar$/.test(f)),
    settled: has('config/almighty/policy.toml'),
    operator: operators.length === 1 ? { uuid: operators[0].uuid, name: operators[0].name } : undefined,
    service: ls(services).filter(f => f.endsWith('.service')).find(f => {
      const unit = [path.join(services, f), ...ls(path.join(services, `${f}.d`)).map(d => path.join(services, `${f}.d`, d))].map(read).join('\n');
      return unit.includes('almighty-gm-host') && (unit.match(/\/[^\s:"]*\/config\/almighty\/token/g) ?? []).some(t => real(t) === real(token));
    }),
  };
}

/** The account of this name: as this server has met it, else, where accounts are checked by Mojang, as Mojang knows it. */
export async function accountOf(name: string, server?: ServerFolder): Promise<{ uuid: string; name: string } | undefined> {
  for (const f of server ? ['usercache.json', 'ops.json', 'whitelist.json'] : []) {
    const met = list(path.join(server!.dir, f)).find(p => String(p.name).toLowerCase() === name.toLowerCase());
    if (met) return { uuid: String(met.uuid), name: String(met.name) };
  }
  if (server && !server.online) return undefined;
  const r = await fetch(`https://api.mojang.com/users/profiles/minecraft/${encodeURIComponent(name)}`);
  if (r.status === 404 || r.status === 204) return undefined;
  if (!r.ok) throw new Error(`Mojang answers HTTP ${r.status}`);
  const p = await r.json() as { id: string; name: string };
  return { uuid: p.id.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5'), name: p.name };
}

/** Which of two versions is newer (SemVer's order): over 0 when `a` is. */
export function compareVersions(a: string, b: string): number {
  const [x, y] = [a, b].map(v => v.replace(/\+.*/, '').split('-'));
  const parts = (p: string[], i: number) => p.slice(i, i + 1).join('').split('.');
  for (let i = 0; i < 2; i++) {
    if (i && (!x[1] || !y[1])) return Number(!x[1]) - Number(!y[1]);   // 1.0.0 is after 1.0.0-alpha.1
    const [p, q] = [parts(x, i), parts(y, i)];
    for (let k = 0; k < Math.max(p.length, q.length); k++) {
      if (p[k] === q[k]) continue;
      if (p[k] === undefined || q[k] === undefined) return p[k] === undefined ? -1 : 1;
      const [m, n] = [Number(p[k]), Number(q[k])];
      return Number.isNaN(m) || Number.isNaN(n) ? (p[k] < q[k] ? -1 : 1) : m - n;
    }
  }
  return 0;
}
