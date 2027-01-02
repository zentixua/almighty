// The installer's questions in a terminal.
import readline from 'node:readline';
import { Writable } from 'node:stream';

export interface Terminal {
  /** Prints `question` and returns the line typed; `hidden`: nothing typed is shown. */
  ask(question: string, hidden?: boolean): Promise<string>;
  /** Gives the terminal to another program, and takes it back. */
  lend<T>(use: () => T): T;
}

export class Stopped extends Error {}

/** How long a pasted secret may go on after its first line end: what was copied from a narrow window has line ends in it. */
const PASTE_MS = 150;

/** Questions on this terminal. Node has no hidden prompt: readline edits the line as always, and its output is dropped. */
export function terminal(): Terminal {
  const one = (question: string, hidden: boolean) => new Promise<string>((resolve, reject) => {
    const out = new Writable({ write(c, _e, done) { if (!hidden) process.stdout.write(c); done(); } });
    Object.defineProperty(out, 'columns', { get: () => process.stdout.columns });
    // No history: the up arrow in a later question would bring a key back in plain sight.
    const rl = readline.createInterface({ input: process.stdin, output: out, terminal: true, historySize: 0 });
    let text: string | undefined;
    const done = () => { rl.close(); };
    rl.on('line', line => {
      const first = text === undefined;
      text = (text ?? '') + line.trim();
      if (!hidden) done(); else if (first) setTimeout(done, PASTE_MS);
    });
    rl.on('close', () => {
      if (hidden) process.stdout.write('\n');
      if (text === undefined) { if (!hidden) process.stdout.write('\n'); reject(new Stopped('stopped')); } else resolve(text);
    });
    if (hidden) process.stdout.write(question); else rl.setPrompt(question), rl.prompt();
  });
  return {
    ask: (question, hidden = false) => one(question, hidden),
    lend(use) {
      // Ctrl+C there is for that program.
      const ignore = () => {};
      process.on('SIGINT', ignore);
      try { return use(); } finally { process.off('SIGINT', ignore); }
    },
  };
}
