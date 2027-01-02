// processes.ts: a killed host's minds' processes are ended by the next host before it resumes their sessions, so a mind is
// never run twice; another process that got the number of one is never touched.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { endLeftovers, running, startTimes } from '../src/processes.js';

const sleeper = async () => {
  const p = spawn(process.execPath, ['-e', 'console.log(1); setTimeout(() => {}, 60000)'], { stdio: ['ignore', 'pipe', 'ignore'] });
  const at = Date.now();
  await once(p.stdout, 'data');
  return { p, at, pid: p.pid! };
};

test('a noted process that still runs is ended; one that only has its number is not', async () => {
  const left = await sleeper(), other = await sleeper();
  try {
    assert.ok(startTimes([left.pid]).has(left.pid));
    const notes = [{ pid: left.pid, at: left.at }, { pid: other.pid, at: other.at - 3_600_000 }];
    assert.deepEqual(running(notes).map(n => n.pid), [left.pid]);
    const gone = once(left.p, 'exit');
    assert.deepEqual(await endLeftovers(notes, 2000), [left.pid]);
    await gone;
    assert.equal(other.p.exitCode ?? other.p.signalCode, null);
    assert.deepEqual(running(notes), []);
  } finally {
    left.p.kill('SIGKILL');
    other.p.kill('SIGKILL');
  }
});

test('nothing noted: nothing found', async () => {
  assert.deepEqual(await endLeftovers([]), []);
});
