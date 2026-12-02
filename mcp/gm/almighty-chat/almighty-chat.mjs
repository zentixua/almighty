#!/usr/bin/env node
// Claude Code "almighty-chat" channel: wakes the game master session when the server has something for it.
// The server decides everything else (E5.6): who is addressed, rights, the deny list, confirmations, the "thinking"
// line players see. The channel follows the event feed (events {mine: true}, long-polled) and turns the events
// router.mjs picks into notifications/claude/channel.
// Channel contract: https://code.claude.com/docs/en/channels-reference
// Settings are environment variables: ALMIGHTY_URL, ALMIGHTY_TOKEN_FILE.
import { readFileSync } from 'node:fs'
import { Server } from '@modelcontextprotocol/sdk/server/index.js'
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js'
import { route } from './router.mjs'

const URL = (process.env.ALMIGHTY_URL || 'http://127.0.0.1:25650').replace(/\/$/, '') + '/rpc'
const TOKEN_FILE = process.env.ALMIGHTY_TOKEN_FILE

// stdout carries the MCP protocol; logs go to stderr.
const log = (...a) => console.error('[almighty-chat]', ...a)

let token = null
async function bridge (method, params = {}, timeoutMs = 70_000) {
  if (!TOKEN_FILE) throw new Error('ALMIGHTY_TOKEN_FILE is not set (config/almighty/token on the server)')
  token ??= readFileSync(TOKEN_FILE, 'utf8').trim()
  const r = await fetch(URL, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ method, params }),
    signal: AbortSignal.timeout(timeoutMs)
  })
  if (r.status === 401) token = null // Token changed: read it again.
  const data = await r.json().catch(() => ({ ok: false, error: { message: `HTTP ${r.status}` } }))
  if (!data.ok) throw new Error(`${method}: ${data.error?.code ?? r.status} ${data.error?.message ?? ''}`)
  return data.result
}

const mcp = new Server(
  { name: 'almighty-chat', version: '0.4.0' },
  {
    capabilities: { experimental: { 'claude/channel': {} } },
    instructions: [
      'Minecraft server events arrive as <channel source="almighty-chat" kind="…" player="…" ticket="…">.',
      'kind="gm" or kind="chat": the server addressed this player\'s message to you; answer with mcp__almighty__say and',
      'for=<ticket> (to=[player] for a private answer), and pass the same ticket as for on every call you make for them.',
      'kind="wake": one of your rules woke you; take its request (events {request: "take"}) and act on it.',
      'kind="rule" state="off": a rule was turned off. kind="lag": the server stalled. kind="server": the bridge restarted.',
      'Rights, refusals and questions to players come from the server; the server shows players that you are thinking.'
    ].join('\n')
  }
)

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

async function push (content, meta) {
  await mcp.notification({ method: 'notifications/claude/channel', params: { content, meta } })
}

async function follow () {
  let after = 0
  let first = true
  let boot = null
  let down = false
  let pause = 2_000
  for (;;) {
    let page
    try {
      page = await bridge('events', { after, wait: first ? 0 : 25, limit: first ? 1000 : 500, mine: true }, 40_000)
    } catch (e) {
      if (!down) {
        log('bridge unreachable:', e.message)
        await push('Almighty bridge unreachable: the server is off or restarting', { kind: 'server', state: 'down' })
        down = true
      }
      await sleep(pause)
      pause = Math.min(pause * 2, 30_000)
      continue
    }
    if (down) {
      await push('Almighty bridge is reachable again', { kind: 'server', state: 'up' })
      down = false
      pause = 2_000
    }
    if (boot !== null && page.boot !== boot) await push('Server restarted', { kind: 'server', state: 'restarted' })
    boot = page.boot
    after = page.next
    if (first) { // Old events are not new: start where the feed ends when the channel launched.
      if (page.events.length < 1000) first = false
      continue
    }
    for (const e of page.events) {
      const out = route(e)
      if (out) await push(out.content, out.meta)
    }
  }
}

await mcp.connect(new StdioServerTransport())
log(`bridge ${URL}`)
follow().catch(e => { log('feed failed:', e); process.exit(1) })
