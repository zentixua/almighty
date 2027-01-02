// The install command, one code for every system: install/install.sh and install.ps1 unpack the release's archive and hand over to
// this. It puts Almighty's jar and the host into a server's folder, the host alone into a player's home, or makes the archive that
// a server on a rented panel needs; asks how Claude is paid, signs in, and says what to do next. Run again, it updates and asks nothing.
// What it writes and for whom: contributing/architecture/harness.md, "The installed host and the mod that starts it".
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { parseArgs, parseEnv } from 'node:util';
import { parse as parseToml } from 'smol-toml';
import { asRoot, boxesNeed } from './box-setup.js';
import { why } from './bridge.js';
import { writePanel } from './panel.js';
import { APP, claudeProgram, completeClaude, DownloadError, downloadTo, inHome, inServer, installVersion, point, releaseUrl, sums, VERSION } from './parts.js';
import { endLeftovers } from './processes.js';
import { accountOf, compareVersions, serverFolder, type ServerFolder } from './server-folder.js';
import { Stopped, terminal, type Terminal } from './terminal.js';

const SITE = 'https://zentixua.github.io/almighty';
const DOCS = `https://github.com/zentixua/almighty/blob/v${VERSION}/docs`;
const KEYS = 'https://platform.claude.com/settings/keys';
const LEGAL = 'https://code.claude.com/docs/en/legal-and-compliance';
const DOLLARS = 5;
/** The folder the install script unpacks this into. */
const UNPACKED = /^almighty-install\.\w{6}$/;
const USAGE = `Installs Almighty, the AI game master, or updates it. In a Minecraft server's folder: the mod and its host. Elsewhere:
  --server <folder>            the server, when this is not its folder
  --player                     this computer is for playing: the host alone, for your own worlds
  --panel                      makes an archive for a server on a rented panel (--arch arm64 for an ARM one)
How Claude is paid, asked when not given (given again, it changes that):
  --pay subscription|key       --key <API key>, or ANTHROPIC_API_KEY; --token <what \`claude setup-token\` printed>
Asked only for a new server whose files do not say it:
  --players friends|anyone     who plays there
  --owner <name>               whose game master it is: a Minecraft name
  --remove                     takes the host and the mod away again; the worlds and Almighty's settings stay
`;

/** Ends the installation with a word to the person, no fault of the program. */
class Refused extends Error {}
const say = (line = '') => console.log(line);

type Pay = { kind: 'key' | 'token'; secret: string } | { kind: 'login' };
interface Options {
  server?: string; player?: boolean; panel?: boolean; arch?: string; pay?: string; key?: string; token?: string;
  players?: string; owner?: string; remove?: boolean; help?: boolean;
}

function options(): Options {
  const text = { type: 'string' } as const, flag = { type: 'boolean' } as const;
  let o: Options;
  try {
    o = parseArgs({ options: { server: text, player: flag, panel: flag, arch: text, pay: text, key: text, token: text, players: text, owner: text, remove: flag, help: flag } }).values;
  } catch (e) { throw new Refused(`${(e as Error).message}\n\n${USAGE}`); }
  const among = (name: 'pay' | 'players' | 'arch', values: string[]) => {
    if (o[name] !== undefined && !values.includes(o[name]!)) throw new Refused(`--${name} is ${values.join(' or ')}`);
  };
  among('pay', ['subscription', 'key']);
  among('players', ['friends', 'anyone']);
  among('arch', ['x64', 'arm64']);
  if ([o.server !== undefined, o.player, o.panel].filter(Boolean).length > 1) throw new Refused('Give one of --server, --player and --panel');
  if (o.remove && o.panel) throw new Refused('--remove takes away what is on this machine: remove it from a panel\'s server in its file manager');
  if (o.key && (o.token || o.pay === 'subscription') || o.token && o.pay === 'key') throw new Refused('Give a key or a subscription, not both');
  if (o.key) o.pay = 'key';
  if (o.token) o.pay = 'subscription';
  return o;
}

/** Asks a person, or ends with the argument that answers. */
class Questions {
  readonly terminal: Terminal | undefined = process.stdin.isTTY && process.stdout.isTTY ? terminal() : undefined;

  async ask(argument: string, question: string, hidden = false): Promise<string> {
    if (!this.terminal) throw new Refused(`There is no terminal to ask in. Give ${argument}`);
    return (await this.terminal.ask(question, hidden)).trim();
  }

  async choose<T>(argument: string, question: string, answers: [string, T][]): Promise<T> {
    if (this.terminal) say(`\n${question}\n${answers.map(([a], i) => `  ${i + 1}  ${a}`).join('\n')}`);
    for (;;) {
      const a = await this.ask(argument, `Your choice [1]: `) || '1';
      if (answers[Number(a) - 1]) return answers[Number(a) - 1][1];
    }
  }
}

function progress() {
  let told = '';
  return (what: string, share = 0) => {
    const percent = Math.floor(share * 100);
    if (!process.stdout.isTTY) { if (told !== what) say(`Downloading ${what}`); told = what; return; }
    const line = `Downloading ${what}: ${percent} %`;
    if (line !== told) process.stdout.write(`\r${line}${share >= 1 ? '\n' : ''}`);
    told = line;
  };
}

// ---- where -----------------------------------------------------------------------------------------------------------

type Place = { kind: 'server'; server: ServerFolder } | { kind: 'player' } | { kind: 'panel' };

async function place(o: Options, q: Questions): Promise<Place> {
  if (o.player) return { kind: 'player' };
  if (o.panel) return { kind: 'panel' };
  let dir = path.resolve(o.server ?? '.');
  let server = serverFolder(dir);
  if (!server && o.server === undefined) {
    if (o.remove && fs.existsSync(inHome())) return { kind: 'player' };
    const answer = await q.choose<'player' | 'server' | 'panel'>('--player, --server <folder> or --panel', `There is no Minecraft server in this folder (${dir}). What is Almighty for?`, [
      ['My own worlds: I play on this computer', 'player'],
      ['A server on this machine, in another folder', 'server'],
      ['A server on a rented panel (Pterodactyl and the like)', 'panel'],
    ]);
    if (answer !== 'server') return { kind: answer };
    dir = path.resolve((await q.ask('--server <folder>', 'The server\'s folder: ')).replace(/^(["'])(.*)\1$/, '$2').replace(/^~(?=[/\\]|$)/, os.homedir()));
    server = serverFolder(dir);
  }
  if (!server) throw new Refused(`There is no Minecraft server in ${dir}. Nothing was installed.`);
  return { kind: 'server', server };
}

/** Refuses a server Almighty cannot run on, before anything is written. Returns its jar's name. */
function jarFor(server: ServerFolder, files: Iterable<string>): string {
  const none = ' Nothing was installed.';
  if (server.other) throw new Refused(`The server in ${server.dir} is ${server.other}. Almighty is a mod: it needs a NeoForge or Fabric server.${none}`);
  const jars = [...files].map(f => ({ f, m: /^almighty-.+\+([\d.]+)-(neoforge|fabric)\.jar$/.exec(f) })).filter(j => j.m);
  const jar = jars.find(({ m }) => m![1] === server.game && m![2] === server.loader);
  if (!jar) {
    const loader = { neoforge: 'NeoForge', fabric: 'Fabric' };
    throw new Refused(`The server in ${server.dir} is Minecraft ${server.game ?? 'of an unknown version'} on ${loader[server.loader!]}. Almighty ${VERSION} is for: `
      + `${jars.map(({ m }) => `${m![1]} on ${loader[m![2] as 'fabric']}`).join(', ')}.${none}`);
  }
  return jar.f;
}

/** Everything in a server's folder is its owner's: the server runs as that user, and only they can read the secret (on Windows:
 * whoever may read the folder). Undefined: no such thing here. */
function ownerOf(dir: string): { uid: number; gid: number } | undefined {
  if (process.platform === 'win32') return undefined;
  const { uid, gid } = fs.statSync(dir), me = process.getuid!();
  if (me !== uid && me !== 0) {
    const name = spawnSync('id', ['-un', String(uid)], { encoding: 'utf8' }).stdout?.trim() || uid;
    throw new Refused(`${dir} belongs to the user ${name}. Run this command as that user or with sudo:\n  curl -fsSL ${SITE}/install.sh | sudo bash\nNothing was installed.`);
  }
  return { uid, gid };
}

/** Under sudo the rest is done as the folder's owner: what that user may write into, root neither runs nor follows. */
function become(to: { uid: number; gid: number } | undefined) {
  if (!to || to.uid === 0 || process.getuid!() !== 0) return;
  const unpacked = path.resolve(APP, '..', '..', '..');
  const hand = (file: string) => {
    fs.lchownSync(file, to.uid, to.gid);
    if (fs.lstatSync(file).isDirectory()) for (const f of fs.readdirSync(file)) hand(path.join(file, f));
  };
  if (UNPACKED.test(path.basename(unpacked))) { hand(unpacked); process.env.HOME = unpacked; }
  process.setgroups!([to.gid]);
  process.setgid!(to.gid);
  process.setuid!(to.uid);
}

// ---- the mod ----------------------------------------------------------------------------------------------------------

/** Does what a running server on Windows refuses, once it has been stopped. */
async function unlocked(q: Questions, what: string, act: () => void | Promise<void>) {
  for (;;) try {
    return await act();
  } catch (e) {
    if (process.platform !== 'win32' || !['EBUSY', 'EPERM', 'EACCES'].includes((e as NodeJS.ErrnoException).code ?? '')) throw e;
    say(`${what} is in use. Stop the server (or the game) first.`);
    await q.ask('the command again once it is stopped', 'Stopped? Press Enter: ');
  }
}

async function installJar(server: ServerFolder, jar: string, sum: string, q: Questions) {
  const mods = path.join(server.dir, 'mods');
  if (server.packwiz) {
    say(server.jars.length ? 'The mod itself comes with your modpack, which keeps it up to date: left as it is.'
      : `This server's mods come from a modpack (packwiz): add Almighty ${VERSION} to the pack. The host is installed.`);
    return;
  }
  const newer = server.jars.find(f => compareVersions(f.slice('almighty-'.length, f.lastIndexOf('+')), VERSION) > 0);
  if (newer) return say(`mods/${newer} is newer than ${VERSION}: left as it is.`);
  fs.mkdirSync(mods, { recursive: true });
  if (!server.jars.includes(jar)) {
    const on = progress(), file = path.join(mods, jar);
    await downloadTo(file, releaseUrl(VERSION, jar), sum, s => on('Almighty', s));
  }
  // Two of them do not load. The new one stands already, so nothing is lost when an old one cannot go.
  for (const old of server.jars) if (old !== jar) await unlocked(q, `mods/${old}`, () => fs.rmSync(path.join(mods, old)));
  say(`mods/${jar}`);
  if (server.loader === 'fabric' && !server.fabricApi) {
    const found = `https://api.modrinth.com/v2/project/fabric-api/version?loaders=["fabric"]&game_versions=["${server.game}"]`;
    const r = await fetch(found);
    const v = r.ok ? (await r.json() as { files: { primary: boolean; url: string; filename: string; hashes: { sha512: string } }[] }[])[0] : undefined;
    const f = v?.files.find(x => x.primary) ?? v?.files[0];
    if (!f) throw new Error(`Fabric API for ${server.game} was not found (${found}: HTTP ${r.status})`);
    const file = path.join(mods, path.basename(f.filename));
    await downloadTo(file, f.url, `sha512-${Buffer.from(f.hashes.sha512, 'hex').toString('base64')}`);
    say(`mods/${path.basename(f.filename)} (Almighty needs it)`);
  }
}

// ---- who pays ---------------------------------------------------------------------------------------------------------

/** Claude Code without any credential of this terminal's. */
const bare = (config?: string): NodeJS.ProcessEnv => ({
  ...Object.fromEntries(Object.entries(process.env).filter(([k]) => !/^(ANTHROPIC|CLAUDE)/.test(k))), ...config ? { CLAUDE_CONFIG_DIR: config } : {},
});

const signedIn = (program: string, config?: string): boolean | undefined => {
  try { return JSON.parse(spawnSync(program, ['auth', 'status'], { encoding: 'utf8', env: bare(config), windowsHide: true }).stdout).loggedIn; } catch { return undefined; }
};

/** Whether Anthropic takes the credential; undefined: it could not be asked. Its list of models costs nothing. */
async function accepted(p: { kind: 'key' | 'token'; secret: string }): Promise<boolean | undefined> {
  const headers: Record<string, string> = p.kind === 'key' ? { 'x-api-key': p.secret } : { authorization: `Bearer ${p.secret}`, 'anthropic-beta': 'oauth-2025-04-20' };
  try {
    const r = await fetch(`${process.env.ANTHROPIC_BASE_URL ?? 'https://api.anthropic.com'}/v1/models?limit=1`, { headers: { ...headers, 'anthropic-version': '2023-06-01' } });
    return r.ok ? true : r.status === 401 ? false : undefined;
  } catch { return undefined; }
}

async function secret(kind: 'key' | 'token', given: string | undefined, q: Questions): Promise<Pay> {
  const [start, argument, question, wrong] = kind === 'key'
    ? ['sk-ant-api', '--key <API key>', `Your Claude API key (make one at ${KEYS}; it stays hidden): `, 'An API key starts with sk-ant-api.']
    : ['sk-ant-oat', '--token <token>', 'Paste the token it printed (it stays hidden): ', 'The token starts with sk-ant-oat.'];
  for (;;) {
    const s = (given ?? await q.ask(argument, question, true)).replace(/\s/g, '');
    const ok = s.startsWith(start) ? await accepted({ kind, secret: s }) : false;
    if (ok !== false) {
      say(ok ? 'Claude is paid for: Anthropic accepts it.' : 'Anthropic could not be asked whether it is valid: the first answer in the game will show it.');
      return { kind, secret: s };
    }
    const reason = s.startsWith(start) ? 'Anthropic does not accept it.' : wrong;
    if (given !== undefined) throw new Refused(reason);
    say(reason);
  }
}

/** Signs in to what pays. `boxes`: only a key or a token from `claude setup-token` can be given to a closed box. */
async function signIn(way: 'key' | 'subscription', o: Options, boxes: boolean, program: string, config: string | undefined, q: Questions): Promise<Pay> {
  if (way === 'key') return secret('key', o.key ?? (process.env.ANTHROPIC_API_KEY || undefined), q);
  if (boxes) {
    if (!o.token) {
      if (!q.terminal) throw new Refused('There is no terminal to sign in. Run `claude setup-token` in one and give what it prints with --token <token>');
      say('\nClaude Code signs you in now. At the end it prints a token: copy it.\n');
      if (q.terminal.lend(() => spawnSync(program, ['setup-token'], { stdio: 'inherit', env: bare() })).status !== 0) throw new Refused('The sign-in did not finish. Run the command again.');
    }
    return secret('token', o.token, q);
  }
  // An owner who asks for it again by name wants another account.
  if (!config && !o.pay && signedIn(program)) { say('Claude Code is signed in on this computer already: the game master uses that.'); return { kind: 'login' }; }
  say('\nClaude Code signs you in now.\n');
  const login = () => spawnSync(program, ['auth', 'login', '--claudeai'], { stdio: 'inherit', env: bare(config) }).status;
  if ((q.terminal ? q.terminal.lend(login) : login()) !== 0 || signedIn(program, config) === false) throw new Refused('The sign-in did not finish. Run the command again.');
  say('Claude is signed in.');
  return { kind: 'login' };
}

export function writePrivate(file: string, text: string) {
  const part = `${file}.${process.pid}`;
  fs.writeFileSync(part, text, { mode: 0o600 });
  fs.renameSync(part, file);
}

export const secretsOf = (p: Pay) => p.kind === 'login' ? undefined
  : `# What pays for Claude. Another: run the install command with --pay.\n${p.kind === 'key' ? 'ANTHROPIC_API_KEY' : 'CLAUDE_CODE_OAUTH_TOKEN'}=${p.secret}\n`;

/** `host.toml` for who pays now; of an older one everything else stays, and so does the owner's own cap for a key. A subscription
 * has limits of its own and no cap in dollars. */
export function settingsFor(p: Pay, old?: string): string {
  const kept = old === undefined ? {} : parseToml(old) as { budget_usd_per_hour?: number; claude_code?: unknown };
  const cap = `budget_usd_per_hour = ${p.kind !== 'key' ? 0 : Number(kept.budget_usd_per_hour) || DOLLARS}`, line = /^[ \t]*budget_usd_per_hour[ \t]*=.*$/m;
  let text = old ?? `# Almighty's host. Yours to change; an update leaves it as it is. Every setting: ${DOCS}/reference/gm-host.md\n\n`
    + `# US dollars the game master may spend in an hour; 0: no cap.\n${cap}\n`;
  if (old !== undefined) text = line.test(old) ? old.replace(line, cap) : `${cap}\n${old}`;
  // Claude Code cannot see the plan behind such a token, and takes Sonnet.
  if (p.kind === 'token' && !kept.claude_code) text += '\n[claude_code]\nmodel = "opus"\n';
  return text;
}

// ---- what the mod is told ---------------------------------------------------------------------------------------------

interface Answers { players?: string; owner?: string }

async function aboutServer(o: Options, q: Questions, server?: ServerFolder): Promise<Answers> {
  const players = o.players ?? (server?.whitelist ? 'friends' : await q.choose('--players friends or --players anyone', 'Who plays on this server?',
    [['Friends: people I know', 'friends'], ['Anyone', 'anyone']]));
  // Nobody checks who is who there, so a name proves nothing.
  if (server && !server.online && !server.loginMod) return { players };
  let owner = server?.operator;
  if (o.owner) owner = await accountOf(o.owner, server);
  else if (owner) say(`The owner is ${owner.name}, this server's operator.`);
  while (!owner) {
    if (o.owner && (!server || server.online)) throw new Refused(`There is no Minecraft account named ${o.owner}.`);
    const name = o.owner ?? await q.ask('--owner <name>', 'Your name in Minecraft (the game master obeys you above all): ');
    owner = name ? await accountOf(name, server) : undefined;
    if (!owner && server && !server.online) {
      say(`${name} has not been on this server yet. Once they have: /almighty owner add ${name} in the server's console.`);
      break;
    }
    if (!owner) say('There is no Minecraft account of that name.');
  }
  return { players, owner: owner?.uuid };
}

// ---- the work ---------------------------------------------------------------------------------------------------------

const DAY = `at most ${DOLLARS} dollars an hour, so up to ${DOLLARS * 24} in a day of play without a pause`;
const wayToPay = async (o: Options, q: Questions) => (o.pay ?? await q.choose('--pay subscription or --pay key', 'The game master is Claude, which is paid. How do you pay?', [
  ['With a Claude subscription: it shares the limits of your plan', 'subscription'],
  [`With an API key, for what is used: ${DAY}`, 'key'],
])) as 'key' | 'subscription';

function boxes(to: { uid: number; gid: number }, q: Questions) {
  const need = boxesNeed(...(process.getuid!() === 0 ? [to.uid, to.gid] : []));
  if (!need) return;
  say('\nThe game master can have a closed workspace of its own on this machine (a shell, files, web pages). For that Linux needs '
    + `${[need.programs.join(', '), 'a permission for bubblewrap'].filter(Boolean).join(' and ')}.`);
  const able = need.script && (process.getuid!() === 0 || spawnSync('sh', ['-c', 'command -v sudo']).status === 0);
  if (able && process.getuid!() !== 0) say('It is set up once, with sudo. To go on without it, press Ctrl+C at the password.');
  const run = () => asRoot(need.script!);
  if (able) q.terminal ? q.terminal.lend(run) : run();
  say(able && !boxesNeed(...(process.getuid!() === 0 ? [to.uid, to.gid] : [])) ? 'The workspace is ready.'
    : 'It goes on without: the game master sees, builds and runs everything in the game. Run this command again with --pay to try once more.');
}

async function install(at: Place, o: Options, q: Questions) {
  const server = at.kind === 'server' ? at.server : undefined;
  const files = server && await sums(VERSION), jar = server && jarFor(server, files!.keys());
  const to = server ? ownerOf(server.dir) : undefined;
  if (server?.service) {
    become(to);
    await installJar(server, jar!, files!.get(jar!)!, q);
    return say(`\nThis server's host runs as a service (${server.service}) and stays as it is. Restart the server.`);
  }
  const root = server ? inServer(server.dir) : inHome();
  const settings = path.join(root, 'host.toml'), secrets = path.join(root, 'host.env');
  const known = fs.existsSync(settings);
  const ours = server && !server.settled && !fs.existsSync(path.join(server.dir, 'config', 'almighty', 'install.json'));

  // Every question first: what follows takes minutes.
  const way = known && !o.pay ? undefined : await wayToPay(o, q);
  let pays = way === 'key' ? await signIn(way, o, false, '', undefined, q) : undefined;
  const answers = ours ? await aboutServer(o, q, server) : undefined;
  const boxed = process.platform === 'linux' && (to?.uid ?? process.getuid!()) !== 0;
  if (boxed && way) boxes(to ?? { uid: process.getuid!(), gid: process.getgid!() }, q);
  become(to);
  say();
  // Before the mod is there: should the sign-in fail and the server start, it knows its owner all the same.
  if (answers) {
    const dir = path.join(server!.dir, 'config', 'almighty');
    fs.mkdirSync(dir, { recursive: true });
    writePrivate(path.join(dir, 'install.json'), JSON.stringify(answers) + '\n');
  }
  await installVersion(root, VERSION, progress(), path.dirname(APP));
  const app = path.join(root, `host-${VERSION}`, 'app');
  say(`${root} (the host ${VERSION})`);
  if (server) await installJar(server, jar!, files!.get(jar!)!, q);

  const config = server && path.join(root, 'claude');
  if (config) fs.mkdirSync(config, { recursive: true, mode: 0o700 });
  if (way) {
    pays ??= await signIn(way, o, boxed, claudeProgram(app), config, q);
    const text = secretsOf(pays);
    if (text) writePrivate(secrets, text); else fs.rmSync(secrets, { force: true });
    writePrivate(settings, settingsFor(pays, known ? fs.readFileSync(settings, 'utf8') : undefined));
  }
  point(root, VERSION);

  say();
  if (pays?.kind === 'key') say(`The game master spends ${DAY}. To change it: budget_usd_per_hour in ${settings}`);
  if (!pays) await checkPays(secrets, claudeProgram(app), config);
  if (way === 'subscription' && answers?.players === 'anyone') say(`Whom a Claude plan may serve: ${LEGAL}`);
  if (server && process.platform === 'linux' && to!.uid === 0) say('This server runs as root, so the game master has no workspace of its own there. In the game it can do everything.');
  if (server && !server.settled && !server.online && !server.loginMod) say('This server does not check accounts (online-mode=false), so nobody in the game counts as the owner.\n'
    + 'What only the owner may decide, you decide in the server\'s console (/almighty confirm, /almighty role and the rest), or you add the login mod MixAuth.');
  say(server ? `Done. Start the server (restart it, if it runs), join it and write:  /gm hello`
    : 'Done. Put Almighty into your game as any other mod (NeoForge or Fabric), open a world and write:  /gm hello');
}

/** An update's word on who pays: it asks nothing, so an expired sign-in is said. */
async function checkPays(secrets: string, program: string, config?: string) {
  const env = fs.existsSync(secrets) ? parseEnv(fs.readFileSync(secrets, 'utf8')) : {};
  const [kind, value] = env.ANTHROPIC_API_KEY ? ['key' as const, env.ANTHROPIC_API_KEY] : ['token' as const, env.CLAUDE_CODE_OAUTH_TOKEN];
  const ok = value ? await accepted({ kind, secret: value }) : signedIn(program, config);
  if (ok === false) say('Claude does not accept the saved sign-in any more, so the game master cannot answer. Run this command again with --pay subscription or --pay key.');
  else if (ok) say('Claude is paid for, as before.');
}

async function panel(o: Options, q: Questions) {
  const way = await wayToPay(o, q), answers = await aboutServer(o, q);
  say();
  // The token is made by Claude Code, so this computer needs it for a moment: in the script's own temporary folder.
  if (way === 'subscription' && !o.token) await completeClaude(APP, undefined, progress());
  const pays = await signIn(way, o, true, claudeProgram(APP), undefined, q);
  const on = progress();
  const file = await writePanel({ plat: `linux-${o.arch ?? 'x64'}`, secrets: secretsOf(pays)!, settings: settingsFor(pays), answers: JSON.stringify(answers) + '\n' }, s => on('the host for the panel', s));
  say(`\n${file} (${Math.round(fs.statSync(file).size / 1e6)} MB)\n`);
  if (pays.kind === 'key') say(`The game master spends ${DAY}. To change it: almighty-host/host.toml on the server.`);
  say(`It holds your sign-in: give it to nobody, and delete it here afterwards. In the panel:
  1  Stop the server. Upload this file into the server's main folder and unpack it there.
  2  Upload Almighty for your server's Minecraft version into mods/: https://github.com/zentixua/almighty/releases/tag/v${VERSION}
  3  Start the server. The first start fetches Claude Code (about 210 MB). Then join and write:  /gm hello`);
}

async function remove(at: Place, q: Questions) {
  const server = at.kind === 'server' ? at.server : undefined;
  if (server) become(ownerOf(server.dir));
  const root = server ? inServer(server.dir) : inHome();
  const jars = server && !server.packwiz ? server.jars : [];
  if (!fs.existsSync(root) && !jars.length) throw new Refused(`Almighty is not installed in ${server?.dir ?? inHome()}.`);
  if (fs.existsSync(root)) {
    // First the mod finds no host to start, then the running one ends.
    fs.rmSync(path.join(root, 'host.json'), { force: true });
    const state = path.join(root, 'state');
    for (const d of fs.existsSync(state) ? fs.readdirSync(state) : []) try {
      await endLeftovers(JSON.parse(fs.readFileSync(path.join(state, d, 'host-state.json'), 'utf8')).processes ?? []);
    } catch { /* never ran */ }
    const app = fs.readdirSync(root).filter(d => d.startsWith('host-')).map(d => path.join(root, d, 'app')).find(a => fs.existsSync(claudeProgram(a)));
    // Claude Code's own sign-in of this folder; on a player's computer it is the player's.
    const config = path.join(root, 'claude');
    if (server && app && fs.existsSync(config)) spawnSync(claudeProgram(app), ['auth', 'logout'], { stdio: 'ignore', env: bare(config), windowsHide: true });
    await unlocked(q, root, () => fs.rmSync(root, { recursive: true, force: true, maxRetries: 5 }));
    say(`${root}: removed`);
  }
  for (const f of jars) { await unlocked(q, `mods/${f}`, () => fs.rmSync(path.join(server!.dir, 'mods', f))); say(`mods/${f}: removed`); }
  say(server ? 'The worlds stay as they are, and so do Almighty\'s settings in config/. Restart the server.' : 'Your worlds stay as they are. Take the mod out of your game as any other.');
}

/** The folder the script unpacked this into goes when the work is done, and with it those of earlier runs: Windows keeps the
 * running program's file, a stopped script all of it. */
function tidyUp() {
  const unpacked = path.resolve(APP, '..', '..', '..'), ours = UNPACKED;
  if (!ours.test(path.basename(unpacked))) return;
  const drop = (dir: string) => { try { fs.rmSync(dir, { recursive: true, force: true }); } catch { /* in use */ } };
  process.on('exit', () => {
    const beside = path.dirname(unpacked);
    for (const d of fs.readdirSync(beside)) try {
      if (ours.test(d) && Date.now() - fs.statSync(path.join(beside, d)).mtimeMs > 3_600_000) drop(path.join(beside, d));
    } catch { /* another's */ }
    for (const f of fs.readdirSync(unpacked)) if (f !== 'almighty-host') drop(path.join(unpacked, f));
    drop(APP);
    drop(unpacked);
  });
}

async function main() {
  tidyUp();
  const o = options();
  if (o.help) return say(USAGE);
  const q = new Questions();
  const at = await place(o, q);
  if (o.remove) return remove(at, q);
  say(`Almighty ${VERSION}`);
  return at.kind === 'panel' ? panel(o, q) : install(at, o, q);
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === import.meta.filename) main().catch(e => {
  const plain = e instanceof Refused || e instanceof Stopped;
  console.error(plain ? (e as Error).message : `It did not work: ${why(e)}${e instanceof DownloadError ? '\nCheck the connection and run the command again: it goes on where it stopped.' : ''}`);
  process.exit(1);
});
