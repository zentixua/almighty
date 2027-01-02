// The archive for a server on a rented panel, which has no terminal: the release's Linux archive with the owner's answers and
// sign-in put in. It stays under the upload limit of the panels' file managers (100 MB): Claude Code is fetched by the host at its first start.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createGunzip, createGzip } from 'node:zlib';
import tar from 'tar-stream';
import { archiveName, downloadTo, releaseUrl, runOf, sums, VERSION } from './parts.js';

export interface PanelFiles { plat: string; secrets: string; settings: string; answers: string }

/** Copies the archive and adds the files; the rights of what is in it stay, whatever system this runs on. */
export async function addTo(archive: string, files: [string, string][], out: string) {
  const pack = tar.pack(), extract = tar.extract();
  const reading = pipeline(fs.createReadStream(archive), createGunzip(), extract);
  const writing = pipeline(pack as unknown as Readable, createGzip(), fs.createWriteStream(out, { mode: 0o600 }));
  const copying = (async () => {
    for await (const e of extract) await pipeline(e, pack.entry(e.header));
    for (const [name, text] of files) pack.entry({ name, mode: name.endsWith('.env') ? 0o600 : 0o644 }, text);
    pack.finalize();
  })();
  await Promise.all([reading, copying, writing]);
}

/** Makes it where the command runs, or in the home folder when that is not writable. Returns its path. */
export async function writePanel(f: PanelFiles, on?: (share: number) => void): Promise<string> {
  const name = archiveName(VERSION, f.plat), sum = (await sums(VERSION)).get(name);
  if (!sum) throw new Error(`Release ${VERSION} has no host for ${f.plat}`);
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-panel-'));
  try {
    const archive = path.join(tmp, name), made = path.join(tmp, 'made');
    await downloadTo(archive, releaseUrl(VERSION, name), sum, on);
    await addTo(archive, [
      ['almighty-host/host.json', JSON.stringify({ run: runOf(VERSION, f.plat) }) + '\n'],
      ['almighty-host/host.toml', f.settings],
      ['almighty-host/host.env', f.secrets],
      ['config/almighty/install.json', f.answers],
    ], made);
    const put = (dir: string) => { const to = path.join(dir, 'almighty-panel.tar.gz'); fs.copyFileSync(made, to); fs.chmodSync(to, 0o600); return to; };
    try { return put(process.cwd()); } catch { return put(os.homedir()); }
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
}
