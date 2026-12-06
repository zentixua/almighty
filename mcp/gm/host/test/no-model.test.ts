// npm test never starts Claude Code or calls a model (.claude/rules/harness.md): only src/main.ts takes the Agent
// SDK's `query` (the real Claude Code), and no test loads main.ts; everything else imports the SDK's types only, so
// the tests run on the fake Claude Code and the stub (src/stub.ts) whatever credentials the machine holds.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');   // dist/test → the package
const files = (dir: string) => fs.readdirSync(path.join(root, dir)).filter(f => f.endsWith('.ts')).map(f => path.join(dir, f));
const SDK = /import\s+(?!type\b)[^;]*from\s+'@anthropic-ai\/claude-agent-sdk'/;

test('only main.ts takes the real Claude Code; tests never load main.ts', () => {
  for (const f of [...files('src'), ...files('test')]) {
    const text = fs.readFileSync(path.join(root, f), 'utf8');
    if (f !== path.join('src', 'main.ts')) assert.ok(!SDK.test(text), `${f} imports a runtime value from the Agent SDK`);
    if (f.startsWith('test')) assert.ok(!/from '\.\.\/src\/main(\.js)?'/.test(text), `${f} loads main.ts`);
  }
});
