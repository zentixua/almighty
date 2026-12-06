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

/** Linux's limit on a socket path (sun_path, 108 bytes with its NUL): Node binds a cut-off path past it. */
export const MAX_SOCKET_PATH = 107;

/** Serve the control socket at `file`. An old socket there is replaced; anything else there is refused, never deleted. */
export async function serveControl(file: string, host: Controlled): Promise<net.Server> {
  if (Buffer.byteLength(file) > MAX_SOCKET_PATH)
    throw new Error(`control_socket ${file} is longer than ${MAX_SOCKET_PATH} bytes (a Unix socket path's limit)`);
  fs.mkdirSync(path.dirname(file), { recursive: true, mode: 0o700 });
  let old: fs.Stats | undefined;
  try {
    old = fs.lstatSync(file);
  } catch {
    old = undefined;
  }
  if (old && !old.isSocket()) throw new Error(`control_socket ${file} exists and is not a socket`);
  if (old) fs.rmSync(file);
  const server = net.createServer(sock => {
    let buf = '';
    sock.setEncoding('utf8');
    sock.on('data', d => {
      buf += d;
      if (buf.length > 4096) {   // no command is this long: a peer that never ends its line is dropped
        sock.destroy();
        return;
      }
      for (let i = buf.indexOf('\n'); i >= 0; i = buf.indexOf('\n')) {
        const line = buf.slice(0, i).trim();
        buf = buf.slice(i + 1);
        if (line) sock.write(JSON.stringify(answer(host, line)) + '\n');
      }
    });
    sock.on('error', () => { /* the client went away */ });
  });
  const mask = process.umask(0o177);
  try {
    await new Promise<void>((res, rej) => server.once('error', rej).listen(file, () => res()));
  } finally {
    process.umask(mask);
  }
  fs.chmodSync(file, 0o600);
  return server;
}
