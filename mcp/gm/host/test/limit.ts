// Loaded into every test file's process (`--import`, package.json): a test that hangs names itself and what is still open,
// where Node's own `--test-timeout` names the file at most, and without it CI's limit for the whole job names nothing.
import { after, afterEach, beforeEach } from 'node:test';
import { ChildProcess } from 'node:child_process';
import { Server, Socket } from 'node:net';

/** Well over the slowest test on CI's slowest machine: one installs the packed host with npm. */
const TEST_MS = 240_000;
/** From the last test on: the file's own `after`, and what its tests left running. */
const END_MS = 90_000;

let timer: NodeJS.Timeout | undefined;

function limit(ms: number, what: string) {
  clearTimeout(timer);
  // Not kept alive by the limit itself: a file with nothing open ends by itself.
  timer = setTimeout(() => {
    console.error(`HANGS: ${what} is not over after ${ms / 1000} s. Open:\n${open().map(o => `  ${o}\n`).join('')}`);
    // A process that holds our output would keep the runner waiting for it.
    for (const h of handles()) if (h instanceof ChildProcess) h.kill('SIGKILL');
    process.exit(1);
  }, ms).unref();
}

/** Handles have no public list with more than their kind. */
const handles = () => (process as unknown as { _getActiveHandles(): unknown[] })._getActiveHandles();

/** What keeps the process alive. */
function open(): string[] {
  return [...handles().map(h => {
    if (h instanceof ChildProcess) return `process ${h.pid} ${h.spawnfile}, exit ${h.exitCode ?? h.signalCode ?? 'none'}: ${h.spawnargs.slice(1).join(' ').slice(0, 200)}`;
    if (h instanceof Server) return `server ${JSON.stringify(h.address())}`;
    if (h instanceof Socket) return `socket ${h.localPort ?? '(pipe)'} to ${h.remotePort ?? '(pipe)'}, ${h.readyState}${h.destroyed ? ', destroyed' : ''}`;
    return String((h as object)?.constructor?.name);
  }), `all: ${process.getActiveResourcesInfo().join(' ')}`];
}

beforeEach(t => limit(TEST_MS, `the test "${(t as { name: string }).name}"`));
afterEach(() => limit(END_MS, 'the time between two tests'));
after(() => limit(END_MS, 'the end of the file (its `after`, or what a test left open)'));
