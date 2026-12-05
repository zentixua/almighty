// The emulated mechanisms the mod lacks, as one in-process MCP server per mind ("gm"): scope, mind, route, file.
// Identity comes from the closure (which session the server was built for), never from parameters.
import { createSdkMcpServer, tool } from '@anthropic-ai/claude-agent-sdk';
import { z } from 'zod';
import type { Host } from './host.js';
import { rootOf } from './scope.js';

const ok = (v: unknown) => ({ content: [{ type: 'text' as const, text: typeof v === 'string' ? v : JSON.stringify(v) }] });
const err = (m: string) => ({ content: [{ type: 'text' as const, text: m }], isError: true });

export function shimFor(host: Host, me: string) {
  const st = host.st;
  return createSdkMcpServer({
    name: 'gm', version: '0.1.0', tools: [
      tool('scope',
        'What is running, grouped by ownership. open {name}: a child scope of your root, becomes your current scope; ' +
        'rules, jobs, bots and areas created by you or your workers go into the current scope. use {name}: make an ' +
        'existing scope current ("" = root). list: every scope of yours with what still runs in it, checked against the ' +
        'server. stop {name}: remove its rules, cancel its jobs, remove its bots, release its areas (children included; ' +
        '"" = everything of yours). Scope names are short words, nested with "/".',
        { action: z.enum(['open', 'use', 'list', 'stop']), name: z.string().optional() },
        async ({ action, name }) => {
          const rec = st.s.minds[me];
          const root = rootOf(me);
          const p = name ? `${root}/${name.replace(/^\/+|\/+$/g, '')}` : root;
          if (action === 'open' || action === 'use') {
            if (action === 'use' && !st.s.scopes[p] && p !== root) return err(`no scope ${name}`);
            host.scopes.ensure(p, me);
            if (action === 'open') { st.s.scopes[p].stopped = undefined; }
            rec.current = p; st.save();
            st.ev('scope_' + action, { mind: me, path: p });
            return ok({ current: p });
          }
          if (action === 'list') {
            host.scopes.ensure(root, me);
            const live = await host.scopes.live(root);
            const tasks = rec.tasks.map(t => ({ task: t.id, description: t.description }));
            return ok({ current: rec.current, scopes: live, background_tasks: tasks });
          }
          const done = await host.scopes.stop(p, `scope stop by ${me}`);
          if (rec.current.startsWith(p)) rec.current = p === root ? root : p.split('/').slice(0, -1).join('/');
          st.save();
          return ok({ stopped: done });
        }),
      tool('mind',
        'Other minds (separate Claude Code sessions with their own brief). open {name, brief, model?}: start one; it ' +
        'hears only what routes or send give it. send {name, text}: deliver text to a mind (it arrives as a message from ' +
        'you, not from a human). list. close {name}.',
        { action: z.enum(['open', 'send', 'list', 'close']), name: z.string().optional(), brief: z.string().optional(),
          text: z.string().optional(), model: z.string().optional() },
        async ({ action, name, brief, text, model }) => {
          if (action === 'list') return ok(Object.values(st.s.minds).filter(m => !m.closed).map(m => ({ name: m.name, player: m.player, model: m.model })));
          if (!name) return err('name is required');
          if (action === 'open') { host.openMind(name, brief ?? '', { model, by: me }); return ok({ opened: name }); }
          if (action === 'close') { host.closeMind(name); return ok({ closed: name }); }
          if (!st.s.minds[name] || st.s.minds[name].closed) return err(`no mind ${name}`);
          host.minds.get(name)?.push(`[mind ${me}] ${text ?? ''}`, { origin: { kind: 'peer', from: me }, priority: 'later' });
          st.ev('mind_send', { from: me, to: name, text });
          return ok({ sent: true });
        }),
      tool('route',
        'Who hears a player\'s lines. add {player, mind, priority?}: that player\'s lines go to that mind (a claim: exactly ' +
        'one mind gets each line; the highest priority wins; without any route a player\'s lines go to their own ' +
        'companion). remove {id}. list.',
        { action: z.enum(['add', 'remove', 'list']), player: z.string().optional(), mind: z.string().optional(),
          priority: z.number().optional(), id: z.string().optional() },
        async ({ action, player, mind, priority, id }) => {
          if (action === 'list') return ok(st.s.routes);
          if (action === 'remove') { st.s.routes = st.s.routes.filter(r => r.id !== id); st.save(); return ok({ removed: id }); }
          if (!player || !mind) return err('player and mind are required');
          const r = { id: `r${Date.now().toString(36)}`, player, mind, priority: priority ?? 10, by: me, created: Date.now() };
          st.s.routes.push(r); st.save(); st.ev('route_add', r);
          return ok(r);
        }),
      tool('file',
        'Versioned documents with readers. read {path}. write {path, text, version?, readers?}: version must be the ' +
        'current one (compare-and-set) when the file exists; readers lists minds that may read it (the writer always ' +
        'may). list.',
        { action: z.enum(['read', 'write', 'list']), path: z.string().optional(), text: z.string().optional(),
          version: z.number().optional(), readers: z.array(z.string()).optional() },
        async ({ action, path, text, version, readers }) => {
          const can = (f: any) => f.owner === me || f.readers.includes(me) || f.readers.includes('*');
          if (action === 'list') return ok(Object.entries(st.s.files).filter(([, f]) => can(f)).map(([p, f]) => ({ path: p, version: f.version })));
          if (!path) return err('path is required');
          const f = st.s.files[path];
          if (action === 'read') return f && can(f) ? ok({ path, text: f.text, version: f.version }) : err(`no file ${path}`);
          if (f && f.owner !== me) return err(`${path} belongs to ${f.owner}`);
          if (f && version !== f.version) return err(`version conflict: ${path} is at version ${f.version}`);
          st.s.files[path] = { text: text ?? '', owner: me, readers: readers ?? f?.readers ?? [], version: (f?.version ?? 0) + 1, written: Date.now() };
          st.save();
          return ok({ path, version: st.s.files[path].version });
        }),
    ],
  });
}
