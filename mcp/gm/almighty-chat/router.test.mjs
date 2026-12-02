import { test } from 'node:test'
import assert from 'node:assert/strict'
import { route } from './router.mjs'

test('a /gm message wakes the session with its ticket', () => {
  const out = route({ type: 'gm', player: 'Alex', ticket: 't1', text: 'build a hut', x: 1, y: 2, z: 3, dimension: 'minecraft:overworld' })
  assert.equal(out.content, 'build a hut')
  assert.deepEqual(out.meta, { kind: 'gm', player: 'Alex', ticket: 't1', dimension: 'minecraft:overworld', x: '1', y: '2', z: '3' })
})

test('chat wakes it only when the server addressed it', () => {
  assert.equal(route({ type: 'chat', player: 'Alex', text: 'hello everyone', addressed: false }), null)
  const out = route({ type: 'chat', player: 'Alex', text: 'almighty, hi', addressed: true, via: 'name', ticket: 't2' })
  assert.equal(out.meta.kind, 'chat')
  assert.equal(out.meta.via, 'name')
  assert.equal(out.meta.ticket, 't2')
})

test('a rule wake asks the session to take its request', () => {
  const out = route({ type: 'wake', rule: 'diamonds', request: 'r1' })
  assert.match(out.content, /requests\.take/)
  assert.deepEqual(out.meta, { kind: 'wake', rule: 'diamonds', request: 'r1' })
})

test('the rest of the feed does not wake it', () => {
  for (const e of [{ type: 'join', player: 'Alex' }, { type: 'command', player: 'Alex' }, { type: 'lag', ms: 500 }, { type: 'job' }]) {
    assert.equal(route(e), null, e.type)
  }
  assert.equal(route({ type: 'lag', ms: 3000 }).meta.kind, 'lag')
  assert.equal(route({ type: 'rule.off', name: 'x', reason: 'budget' }).meta.state, 'off')
})
