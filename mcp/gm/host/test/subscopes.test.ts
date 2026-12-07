// A subagent's scope path (game 07.12): a child of the mind's current scope named by its type and id, shared at the
// depth limit, fresh after a stop.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MAX_DEPTH, subagentPath } from '../src/subscopes.js';

test('a subagent\'s scope is <type>-<first 8 of its id> below the mind\'s current scope', () => {
  assert.equal(subagentPath('mind:judge', 'almighty:worker', 'ac857e89ef75192c7'), 'mind:judge/worker-ac857e89');
  assert.equal(subagentPath('mind:judge/game', 'general purpose!', 'af70f3e7'), 'mind:judge/game/generalpurpose-af70f3e7');
  assert.equal(subagentPath('mind:judge', undefined, 'x1'), 'mind:judge/agent-x1');
  assert.equal(subagentPath('mind:judge', 'a'.repeat(40), 'id'), `mind:judge/${'a'.repeat(20)}-id`, 'at most 32 a segment');
  assert.equal(subagentPath('mind:judge', 'worker', 'ac857e89', 1), 'mind:judge/worker-ac857e89-2', 'after a stop');
  assert.ok(subagentPath('mind:judge', 'a'.repeat(40), 'ac857e89', 120)!.split('/')[1].length <= 32, 'a restart stays within a segment');
  const deep = 'mind:judge' + '/x'.repeat(MAX_DEPTH);
  assert.equal(subagentPath(deep, 'worker', 'ac857e89'), undefined, 'at the depth limit it shares the current scope');
  assert.ok(subagentPath('mind:judge' + '/x'.repeat(MAX_DEPTH - 1), 'worker', 'ac857e89'));
});
