// Builds what the install command fetches, for every system on one machine: `npm run archives -- [outdir] [platform …]`, after
// `npm ci` and `npm run build`. Into `outdir` go almighty-host-<version>-<platform>.tar.gz (the host with its packages and
// its own Node.js, no Claude Code: `claude.json` says where Anthropic has it) and the scripts install.sh and install.ps1, which
// carry the version and the checksums. `ALMIGHTY_VERSION`: another version than gradle.properties' (tests of an update).
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { stage, version as modVersion } from './pack.mjs';

// The newest release of a long-term line, with its checksums from https://nodejs.org/dist/v<NODE>/SHASUMS256.txt.
const NODE = '24.24.0';
const SUMS = {
  'linux-x64': 'dde10a3a9dc4b3a942ecd0aef322dd9ed3ad869eebe7988cfba8101efd6ea937',
  'linux-arm64': 'b6f6681e3560e4d61ffbcd6686e25640624276f4b6b28015647bbeee0fb9a5a8',
  'darwin-x64': '584e8ea7a28ae61bd74d550c23883026b6febf7c0def35588a0ff62128875272',
  'darwin-arm64': 'a729e07b7a04780eaf657544ab0a6d6c25a64a06f835cbc4caf50d9fe4126e14',
  'win32-x64': '97cde0e6f2bfc44422cdb37ea507ca06f257b8bd70852ee532d44684e46561fc',
};

// What only editors and debuggers read: half of the packages' files, and Windows writes small files slowly.
const UNUSED = ['.bin', '*.ts', '*.mts', '*.cts', '*.map'];

const host = import.meta.dirname, [outdir, ...only] = process.argv.slice(2);
const out = path.resolve(outdir ?? path.join(host, 'archives'));
const version = process.env.ALMIGHTY_VERSION ?? modVersion;
const sha256 = f => createHash('sha256').update(fs.readFileSync(f)).digest('hex');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-archives-'));
try {
  fs.mkdirSync(out, { recursive: true });
  // The host's packages by its lock file, without what belongs to one system: the lock names Claude Code's package for each.
  const app = path.join(tmp, 'app');
  stage(app, version);
  const mine = fs.readFileSync(path.join(app, 'package.json'), 'utf8');
  for (const f of ['package.json', 'package-lock.json']) fs.copyFileSync(path.join(host, f), path.join(app, f));   // npm ci wants the two as they are
  execFileSync(process.execPath, [process.env.npm_execpath, 'ci', '--omit=dev', '--omit=optional', '--ignore-scripts', '--no-audit', '--no-fund'],
    { cwd: app, stdio: ['ignore', 'ignore', 'inherit'] });
  const { packages } = JSON.parse(fs.readFileSync(path.join(app, 'package-lock.json'), 'utf8'));
  fs.writeFileSync(path.join(app, 'package.json'), mine);
  fs.unlinkSync(path.join(app, 'package-lock.json'));
  fs.writeFileSync(path.join(app, 'claude.json'), JSON.stringify(Object.fromEntries(Object.keys(SUMS).map(p => {
    const { version, resolved, integrity } = packages[`node_modules/@anthropic-ai/claude-agent-sdk-${p}`];
    return [p, { version, url: resolved, integrity }];
  })), null, 2) + '\n');

  const sums = {};
  for (const p of only.length ? only : Object.keys(SUMS)) {
    const windows = p.startsWith('win32'), name = `node-v${NODE}-${p.replace('win32', 'win')}`, file = path.join(tmp, `${name}.${windows ? 'zip' : 'tar.gz'}`);
    execFileSync('curl', ['-fsSL', '--retry', '3', `https://nodejs.org/dist/v${NODE}/${path.basename(file)}`, '-o', file]);
    if (sha256(file) !== SUMS[p]) throw new Error(`${path.basename(file)}: wrong sha256`);
    // Node.js itself and its licence; npm and the headers are not used.
    const parts = [`${name}/${windows ? 'node.exe' : 'bin/node'}`, `${name}/LICENSE`];
    if (windows) execFileSync('unzip', ['-q', file, ...parts, '-d', tmp]); else execFileSync('tar', ['-xzf', file, '-C', tmp, ...parts]);
    const whole = path.join(tmp, p, 'almighty-host', `host-${version}`);
    fs.mkdirSync(whole, { recursive: true });
    fs.renameSync(path.join(tmp, name), path.join(whole, 'node'));
    fs.cpSync(app, path.join(whole, 'app'), { recursive: true });
    const archive = path.join(out, `almighty-host-${version}-${p}.tar.gz`);
    // No names of this machine's user, and ustar: no entry kinds beyond files, folders and links.
    execFileSync('tar', ['--format=ustar', '--owner=0', '--group=0', '--numeric-owner', '--sort=name', ...UNUSED.map(u => `--exclude=${u}`), '-C', path.join(tmp, p), '-czf', archive, 'almighty-host']);
    sums[p] = sha256(archive);
    console.log(`${archive} (${(fs.statSync(archive).size / 1e6).toFixed(1)} MB)`);
  }
  for (const f of ['install.sh', 'install.ps1']) {
    fs.writeFileSync(path.join(out, f), fs.readFileSync(path.join(host, 'install', f), 'utf8')
      .replaceAll('@VERSION@', version).replace(/@SUM ([\w-]+)@/g, (_, p) => sums[p] ?? 'not-built'));
  }
} finally {
  fs.rmSync(tmp, { recursive: true, force: true });
}
