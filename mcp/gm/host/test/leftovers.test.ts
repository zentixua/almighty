// leftovers.ts: a killed host's minds' processes are ended by the next host before it resumes their sessions, so
// a mind is never run twice (README "Restart"); a process working elsewhere is never touched.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { endLeftovers, leftoverPids } from '../src/leftovers.js';

const exited = (p: ReturnType<typeof spawn>) => new Promise<void>(r => (p.exitCode !== null || p.signalCode !== null ? r() : p.once('exit', () => r())));

test('a process left in a mind directory is ended; one elsewhere is not', { skip: process.platform !== 'linux' && 'leftovers are found through /proc, which only Linux has' }, async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'host-left-'));
  const mind = path.join(dir, 'minds', 'companion-a');
  const other = path.join(dir, 'elsewhere');
  fs.mkdirSync(mind, { recursive: true });
  fs.mkdirSync(other);
  const left = spawn('sleep', ['60'], { cwd: mind, stdio: 'ignore' });
  const beside = spawn('sleep', ['60'], { cwd: other, stdio: 'ignore' });
  try {
    await new Promise(r => setTimeout(r, 200));
    assert.deepEqual(leftoverPids(path.join(dir, 'minds')), [left.pid]);
    assert.deepEqual(await endLeftovers(path.join(dir, 'minds'), 2000), [left.pid]);
    await exited(left);
    assert.equal(beside.exitCode, null);
    assert.equal(beside.signalCode, null);
  } finally {
    left.kill('SIGKILL');
    beside.kill('SIGKILL');
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('no minds directory: nothing found', () => {
  assert.deepEqual(leftoverPids(path.join(os.tmpdir(), 'host-left-none', 'minds')), []);
});
