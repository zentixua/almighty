// The host's local control socket (off unless `control_socket` is set): one JSON command per line from a process of
// the host's own user, one JSON answer per line. Today one command: `{"compact": "<mind>"}` asks that mind's session
// for Claude Code's `/compact` (the live measurement's context check, tools/live, forces a compaction this way).
// The mod's protocol has no such lever (compaction is the session's, not the world's), and an HTTP port would be
// reachable by every local user: a Unix socket in a 0700 directory, mode 0600, is reachable only by the owner.
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';

export interface Controlled {
  compact(mind: string): boolean;
}

export function answer(host: Controlled, line: string): Record<string, unknown> {
  let cmd: unknown;
  try {
    cmd = JSON.parse(line);
  } catch {
    return { ok: false, error: 'not JSON' };
  }
  if (cmd && typeof cmd === 'object' && typeof (cmd as { compact?: unknown }).compact === 'string') {
    const mind = (cmd as { compact: string }).compact;
    return host.compact(mind) ? { ok: true } : { ok: false, error: `no live mind ${mind}` };
  }
  return { ok: false, error: 'unknown command: {"compact": "<mind>"}' };
}

/** Serve the control socket at `file` (an old socket file there is replaced). */
export async function serveControl(file: string, host: Controlled): Promise<net.Server> {
  fs.mkdirSync(path.dirname(file), { recursive: true, mode: 0o700 });
  fs.rmSync(file, { force: true });
  const server = net.createServer(sock => {
    let buf = '';
    sock.setEncoding('utf8');
    sock.on('data', d => {
      buf += d;
      for (let i = buf.indexOf('\n'); i >= 0; i = buf.indexOf('\n')) {
        const line = buf.slice(0, i).trim();
        buf = buf.slice(i + 1);
        if (line) sock.write(JSON.stringify(answer(host, line)) + '\n');
      }
    });
    sock.on('error', () => { /* the client went away */ });
  });
  const old = process.umask(0o177);
  try {
    await new Promise<void>((res, rej) => server.once('error', rej).listen(file, () => res()));
  } finally {
    process.umask(old);
  }
  fs.chmodSync(file, 0o600);
  return server;
}
