// npm test never calls a model (.claude/rules/harness.md): only src/main.ts takes the Agent SDK's `query` (the real
// Claude Code), and no test loads main.ts; everything else imports the SDK's types only, so the tests run on the fake
// Claude Code and the stub (src/stub.ts) whatever credentials the machine holds. The one exception, engine.test.ts, runs
// the bundled Claude Code against a local stand-in for the model and drops every credential first.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');   // dist/test → the package
const files = (dir: string) => fs.readdirSync(path.join(root, dir)).filter(f => f.endsWith('.ts')).map(f => path.join(dir, f));
const SDK = /import\s+(?!type\b)[^;]*from\s+'@anthropic-ai\/claude-agent-sdk'/;

const ENGINE = path.join('test', 'engine.test.ts');

test('only main.ts and engine.test.ts take the real Claude Code; tests never load main.ts', () => {
  for (const f of [...files('src'), ...files('test')]) {
    const text = fs.readFileSync(path.join(root, f), 'utf8');
    if (f !== path.join('src', 'main.ts') && f !== ENGINE) assert.ok(!SDK.test(text), `${f} imports a runtime value from the Agent SDK`);
    if (f.startsWith('test')) assert.ok(!/from '\.\.\/src\/main(\.js)?'/.test(text), `${f} loads main.ts`);
  }
});

test('engine.test.ts drops the machine\'s credentials and points Claude Code at its own fake model', () => {
  const text = fs.readFileSync(path.join(root, ENGINE), 'utf8');
  assert.ok(text.indexOf('delete process.env[k]') > 0 && text.indexOf('ANTHROPIC_BASE_URL: model.url') > 0);
});
