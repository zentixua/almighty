// Packs the built host as the npm package almighty-gm-host-<mod version>.tgz: `npm run pack -- [outdir]`, after
// `npm ci` and `npm run build` (or `npm test`). The release attaches this file (docs/install/gm-host.md).
//
// npm does the packing (`npm pack`; what goes in is package.json's `files`). It packs a staging folder and not this one,
// because the package holds what lives elsewhere in the repository: the plugin (tracked files, without evals/), the
// licence, the mod's version, and a README whose links open the docs at this release's tag (contributing/docs-style.md).
// A `prepack` script here would write all of that into the checkout, and npm reads the version before it runs one.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const host = import.meta.dirname;
const root = path.resolve(host, '..', '..', '..');
const fail = why => { throw new Error(`pack: ${why}`); };
export const version = /^mod_version=(.+)$/m.exec(fs.readFileSync(path.join(root, 'gradle.properties'), 'utf8'))?.[1].trim() ?? fail('no mod_version in gradle.properties');
const plugin = execFileSync('git', ['ls-files', '-z', 'plugin/almighty', ':(exclude)plugin/almighty/evals'],
  { cwd: root, encoding: 'utf8' }).split('\0').filter(Boolean);

/** Lays the package out in `dir`: what the npm package holds, and the app in the install command's archives (archives.mjs). */
export function stage(dir, version) {
  if (!fs.existsSync(path.join(host, 'dist', 'src', 'main.js'))) fail('build the host first (npm ci && npm run build)');
  if (!process.env.npm_execpath) fail('run it through npm (npm run pack, npm run archives)');
  // `private` stays in the checkout only: it stops a stray `npm publish` there, and would stop the owner's of this file.
  const { scripts, devDependencies, private: _, ...pkg } = JSON.parse(fs.readFileSync(path.join(host, 'package.json'), 'utf8'));
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, 'package.json'), JSON.stringify({ ...pkg, version }, null, 2) + '\n');
  fs.cpSync(path.join(host, 'dist', 'src'), path.join(dir, 'dist', 'src'), { recursive: true, filter: f => !f.endsWith('.map') });
  for (const f of fs.readdirSync(host)) {
    if (f === 'host.example.toml' || /\.(service|timer)$/.test(f)) fs.copyFileSync(path.join(host, f), path.join(dir, f));
  }
  fs.copyFileSync(path.join(root, 'LICENSE'), path.join(dir, 'LICENSE'));
  const main = 'https://github.com/zentixua/almighty/blob/main/docs/';
  fs.writeFileSync(path.join(dir, 'README.md'),
    fs.readFileSync(path.join(host, 'README.md'), 'utf8').replaceAll(main, main.replace('/main/', `/v${version}/`)));
  for (const f of plugin) {
    fs.mkdirSync(path.dirname(path.join(dir, f)), { recursive: true });
    fs.copyFileSync(path.join(root, f), path.join(dir, f));
  }
}

if (process.argv[1] === import.meta.filename) {
  const out = path.resolve(process.argv[2] ?? path.join(host, 'pack'));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-gm-host-pack-'));
  try {
    stage(dir, version);

    fs.mkdirSync(out, { recursive: true });
    const answer = execFileSync(process.execPath, [process.env.npm_execpath, 'pack', '--json', '--pack-destination', out],
      { cwd: dir, encoding: 'utf8' });
    const packed = Object.values(JSON.parse(answer))[0];   // npm 10 answers a list, npm 12 an object by package name

    // What an owner needs is there, and nothing that should not be (sources, tests, evals, installed packages).
    const files = packed.files.map(f => f.path);
    for (const f of ['dist/src/main.js', 'dist/src/box-run.js', 'dist/src/gm.js', 'host.example.toml', 'LICENSE', 'README.md',
      'almighty-gm-host.service', 'almighty-gm-host-update.service', 'almighty-gm-host-update.timer', ...plugin]) {
      if (!files.includes(f)) fail(`${f} is missing`);
    }
    const stray = files.filter(f => /(^|\/)(node_modules|test|evals)\/|\.(ts|map|tgz)$/.test(f));
    if (stray.length) fail(`these do not belong in the package: ${stray.join(', ')}`);
    if (packed.filename !== `almighty-gm-host-${version}.tgz`) fail(`unexpected file name ${packed.filename}`);
    console.log(`${path.join(out, packed.filename)} (${files.length} files, ${packed.size} bytes)`);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}
