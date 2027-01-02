// How a delivery enters a mind's conversation: the envelope the base instruction describes
// (`[player Alex · via chat · 10:02:15 · delivery d7] text`, `[rule …]`, `[mind …]`, `[host …]`, `[event …]`) and the
// SDK message around it. A person's own line is human input (`origin: {kind: "human"}`); everything else is a declared
// scheduled run (`origin: task-notification / scheduled-trigger`), which Claude Code frames as a scheduled delivery,
// never as the user's words, in the middle of a turn too. Both are read at the next tool boundary (`priority: "next"`).
import { randomUUID } from 'node:crypto';
import type { SDKUserMessage } from '@anthropic-ai/claude-agent-sdk';
import type { Delivery, Stop, Touch } from './protocol.js';

/** An SDK user message with the uuid the host matches results by. */
export type Msg = SDKUserMessage & { uuid: string };

export type Clock = (t: number) => string;

/** HH:MM:SS of a server time, in the given zone (empty: the host's own). */
export function clock(timeZone = ''): Clock {
  const fmt = new Intl.DateTimeFormat('en-GB', {
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23', ...(timeZone ? { timeZone } : {}),
  });
  return (t: number) => fmt.format(new Date(t));
}

/** The envelope head's kinds the base names; any other source is an `event` of its stream kind. */
const KINDS = new Set(['player', 'rule', 'mind', 'host']);

function head(d: Delivery): string {
  const kind = d.source?.kind ?? 'event';
  const name = d.source?.name ? ` ${d.source.name}` : '';
  if (d.kind === 'line') return `player${name}${d.via ? ` · via ${d.via}` : ''}`;
  return KINDS.has(kind) && kind !== 'player' ? `${kind}${name}` : `event ${kind}${name}`;
}

/** `in: scope mind:raid-host/raid (paused), claim raid-join→raid-host`: what touches the line's person, or ''. */
export function touchingText(touching: Touch[] | undefined): string {
  const parts: string[] = [];
  for (const t of touching ?? []) {
    if (t.more) parts.push(`${t.more} more`);
    else if (t.kind === 'scope' && t.path) parts.push(`scope ${t.path}${t.state === 'paused' ? ' (paused)' : ''}`);
    else if (t.kind === 'claim' && t.rule) parts.push(`claim ${t.rule}${t.mind ? `→${t.mind}` : ''}`);
  }
  return parts.length ? `in: ${parts.join(', ')}` : '';
}

/** `at 12 64 -30 minecraft:overworld · looking at minecraft:chest 13 64 -31`: where the person stood and what their
 * crosshair was on, or ''. An entity goes by type and uuid, a player by name: a mob's name is a player's words
 * (a name tag), which never enter the head. */
export function placeText(d: Delivery): string {
  const parts: string[] = [];
  if (d.x !== undefined) parts.push(`at ${d.x} ${d.y} ${d.z} ${d.dimension}`);
  const { block, pos, entity, scope } = d.looking_at ?? {};
  if (entity) {
    const what = entity.type === 'minecraft:player' ? `player ${entity.name}` : `${entity.type} ${entity.uuid}`;
    parts.push(`looking at ${what}${scope ? ` of scope ${scope}` : ''}`);
  } else if (block) parts.push(`looking at ${block} ${pos?.join(' ')}`);
  return parts.join(' · ');
}

/** `cut`: the process ended while a turn was reading it, and it is handed over again to the same conversation. */
export function deliveryText(d: Delivery, at: Clock, cut = false): string {
  let tail = cut ? ' · handed over again: the process ended while you were on it; what you did for it stands above' : '';
  const place = d.kind === 'line' ? placeText(d) : '';
  if (place) tail += ` · ${place}`;
  const touching = d.kind === 'line' ? touchingText(d.touching) : '';
  if (touching) tail += ` · ${touching}`;
  const lacks = d.kind === 'line' ? (d.lacks ?? []).filter(Boolean) : [];
  if (lacks.length) {
    // One sentence when every power has the same; otherwise each says which power it is for.
    const said = lacks.filter(p => d.allow?.[p]);
    const same = new Set(said.map(p => d.allow![p])).size === 1;
    const who = same ? d.allow![said[0]] : said.map(p => `${p}: ${d.allow![p]}`).join(' ');
    tail += ` · speaker lacks: ${lacks.join(', ')}${said.length ? ` (${who})` : ''}`;
  }
  if (d.redelivered) {
    // The server says of each whether it still runs. An older one names only those that ended, so none named is not "nothing done".
    const done = (d.effects ?? []).map(e => e.summary).filter(Boolean);
    tail += ` · redelivered after a restart; ${done.length ? `calls made for it before: ${done.join('; ')}` : 'the server names no call made for it'}`;
  }
  // A player's long text (the /gm box) keeps its line breaks; each line after the first is marked as theirs, so no line
  // of it can start an envelope and pass for another speaker or a note.
  // What others had said comes under it, each on a line of its own that no text of the speaker's can start (theirs start with │).
  const chat = (d.chat ?? []).map(c => `\nchat before it · ${c.player} · ${at(c.time)}: ${c.text.replace(/\s+/g, ' ')}`).join('');
  return `[${head(d)} · ${at(d.time)} · delivery ${d.delivery}${tail}] ${d.text.replace(/\n/g, '\n│ ')}${chat}`;
}

/** What a head `deliveryText` wrote says: its kind (`player`, `rule`, `mind`, `host`, `event`), the name after it,
 * the delivery id and whether it was handed over again after a restart. Null for anything else (a stop line, a host
 * notice). The stub (stub.ts) reads a line as a model would, by its envelope, to know whom to answer. */
export function readHead(text: string): { kind: string; name?: string; delivery: string; redelivered: boolean } | null {
  if (!text.startsWith('[')) return null;
  const parts = text.slice(1).split(' · ');
  const at = parts.findIndex(p => p.startsWith('delivery '));
  if (at < 1) return null;
  const [kind, ...name] = parts[0].split(' ');
  const delivery = parts[at].slice('delivery '.length).split(/[\] ]/)[0];
  if (!delivery) return null;
  return { kind, name: name.join(' ') || undefined, delivery, redelivered: parts.slice(at + 1).some(p => p.startsWith('redelivered after a restart')) };
}

/** `unread`: tasks that had finished, whose word the ended process took with it. */
export function stopText(s: Stop, tasks: string[], at: Clock, unread: string[] = []): string {
  const who = s.by ? `player ${s.by} · via /gm stop` : 'host · stop';
  const bg = tasks.length ? ` Background tasks stopped: ${tasks.join('; ')}.` : ' No background task was running.';
  const done = unread.length ? ` Finished before that, though you may not have read its result: ${unread.join('; ')}.` : '';
  return `[${who} · ${at(s.time)} · stop ${s.stop}] ${s.text}${bg}${done}`;
}

export function hostText(text: string, t: number, at: Clock): string {
  return `[host · ${at(t)}] ${text}`;
}

/** `fireReason` must be 1–32 lowercase letters or underscores, or Claude Code drops it. */
function fireReason(kind: string): string {
  const r = kind.toLowerCase().replace(/[^a-z_]/g, '_').slice(0, 32);
  return r || 'note';
}

/** What every message the host builds from others' words carries: Claude Code delivers the text as written and reads no
 * syntax of its own in it. */
const AS_WRITTEN = { client_composed: true } as const;

/** A person's words (their line, their stop): human input. */
export function humanMessage(text: string): Msg {
  return {
    type: 'user', message: { role: 'user', content: text }, parent_tool_use_id: null,
    priority: 'next', origin: { kind: 'human' }, ...AS_WRITTEN, uuid: randomUUID(), session_id: '',
  };
}

/** A note (rules, other minds, timers, the server, the host): a declared scheduled run, read in the running turn. */
export function noteMessage(text: string, reason: string): Msg {
  return {
    type: 'user', message: { role: 'user', content: text }, parent_tool_use_id: null,
    priority: 'next', origin: { kind: 'task-notification', subkind: 'scheduled-trigger', fireReason: fireReason(reason) },
    ...AS_WRITTEN, uuid: randomUUID(), session_id: '',
  };
}

export function deliveryMessage(d: Delivery, at: Clock, cut = false): Msg {
  const text = deliveryText(d, at, cut);
  return d.kind === 'line' ? humanMessage(text) : noteMessage(text, d.source?.kind ?? 'note');
}
