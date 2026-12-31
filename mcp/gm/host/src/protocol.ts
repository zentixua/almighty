// The host protocol: what the mod sends the host agent over `/rpc` and what the host answers. The mod
// owns routing, scopes, files, the fence and the inbox; these types are the whole of what crosses to the host.

/** One live mind as `host.minds` lists it and an `open` item carries it. */
export interface MindInfo {
  name: string;
  /** The mind's own bearer token for `/mcp`. Never logged. */
  token: string;
  brief: string;
  /** Any Claude Code model alias or id, passed to Claude Code as it is. Empty: Claude Code's default (no option). */
  model?: string;
  effort?: string;
  drop?: string[];
  delivery?: 'live' | 'batch';
  batch_s?: number;
  session_id?: string | null;
  /** When it was opened (epoch ms): tells a mind from an earlier one of its name, as after a change of the world. */
  opened?: number;
  scope?: string;
  /** Of `workspace`, `web` and `engine`: what the mind holds, computed by the mod like every right (its opener's
   * rights capped by the persons it serves, minus `drop`). `workspace`: a box with the full toolset; `web`: the web
   * from the box; `engine`: only with the host's `isolation = "none"`, the full toolset without a box. */
  powers?: string[];
  /** For each power the mind lacks: who can give it, as the last sentence of a refusal ("Ann can allow it."), so
   * the mind answers a request for it as the bridge answers a refused call. */
  allow?: Record<string, string>;
}

/** Who a delivery is from, stamped by the mod (`source`). */
export interface Source {
  kind: string;
  name?: string;
}

/** A call with effects made for a delivery before a restart (a redelivery); its words say when it still runs. */
export interface Effect {
  summary: string;
}

export type Item =
  | ({ kind: 'open' } & MindInfo)
  | ({ kind: 'set'; mind: string } & Partial<Omit<MindInfo, 'name'>>)
  | { kind: 'close'; mind: string; reason?: string }
  | Delivery
  | Stop;

/** A person's own line (`line`) or a note from a rule, another mind, a timer or the server (`note`). */
export interface Delivery {
  kind: 'line' | 'note';
  mind: string;
  /** `d<seq>`: acked with `host.ack` when the turn that read it ended. */
  delivery: string;
  source: Source;
  /** How a person's line came in: chat, gm, voice, click. */
  via?: string;
  /** On a person's line: where they stood when they spoke. Absent, as `looking_at`, when the mind may not look at them. */
  dimension?: string;
  x?: number;
  y?: number;
  z?: number;
  /** On a person's line: what was under their crosshair then, a block or an entity. Absent when nothing was. */
  looking_at?: Look;
  /** On a person's line that called nobody (`via` conversation or alone): what others had said in the open chat since their
   * line before, oldest first. Absent when nobody had. */
  chat?: { player: string; text: string; time: number }[];
  /** Server time of the event, epoch ms. */
  time: number;
  text: string;
  /** Delivered before a host or server restart and not acked then. */
  redelivered?: boolean;
  /** On a person's line: what touches them now (the mod's, bounded): live scopes serving them or holding their
   * grant, and the rules claiming their lines. Absent when nothing does. */
  touching?: Touch[];
  /** On a person's line: those of the mind's powers (`workspace`, `web`) the person does not hold. */
  lacks?: string[];
  /** With `lacks`: who can give the person each power they lack, as a refusal's last sentence. */
  allow?: Record<string, string>;
  effects?: Effect[];
}

/** What a person's crosshair is on ({@link Delivery.looking_at}): `block` at `pos`, or `entity`, with the scope that made it. */
export interface Look {
  block?: string;
  pos?: number[];
  entity?: { type: string; uuid: string; name?: string };
  scope?: string;
}

/** One thing touching a person ({@link Delivery.touching}); `more` alone: how many more were left out. */
export interface Touch {
  kind?: 'scope' | 'claim';
  path?: string;
  rule?: string;
  mind?: string;
  state?: string;
  priority?: number;
  more?: number;
}

/** A person's `/gm stop` (or a scope stop) reaching this mind. The mod has already fenced it and turned its work off. */
export interface Stop {
  kind: 'stop';
  mind: string;
  /** Stop id, echoed in `host.stopped`. */
  stop: string;
  by?: string;
  time: number;
  /** The mod's account of what it turned off. */
  text: string;
}

export interface PollResult {
  next: number;
  items: Item[];
}

export interface Task {
  id: string;
  description: string;
}
/** A task in a report; work that waits to go on is one without a description. */
export type OpenTask = Pick<Task, 'id'> & Partial<Task>;

/** `host.limit` reasons: `budget` (the host's hourly cap), `model_limit` (the provider's rate limit or overload),
 * `limit` (no room under max_live), `failed` (the mind's process keeps failing to start or run), `workspace` (no box
 * can be built here, or a mind's box went over its disk cap; `detail` says why and the fix). */
export type LimitReason = 'budget' | 'model_limit' | 'limit' | 'failed' | 'workspace';

/** Destinations one mind's box asked for since the last report (the egress audit). */
export interface EgressCount {
  host: string;
  allowed: number;
  denied: number;
}

/** The host's side of the protocol, as the host calls it. `Bridge` implements it over HTTP; tests use a fake bridge server. */
export interface HostApi {
  poll(after: number | undefined, waitS: number): Promise<PollResult>;
  minds(): Promise<MindInfo[]>;
  session(mind: string, sessionId: string): Promise<void>;
  /** `reply`: the last text of the turn that read `delivery`, when it read that one person's lines alone; the mod says
   * it to the person when the turn said and did nothing for them. `also`: the person's further lines handed over with
   * `delivery` as one message; the mod answers the person once for all of them. */
  ack(mind: string, delivery: string, reply?: string, also?: string[]): Promise<void>;
  /** `busy`: a turn runs, a background task lives, or one just ended (the mod keeps whom the work acts for, as it does while
   * `tasks` names any; only `busy` lifts a limit). */
  report(mind: string, tasks: OpenTask[], spendUsd: number, busy: boolean, egress?: EgressCount[]): Promise<void>;
  stopped(mind: string, stop: string): Promise<void>;
  /** `until`: when the hold lifts (epoch ms), when the host knows (the provider's reset time, the budget's free
   * time); the mod tells the people waiting. */
  limit(reason: LimitReason, mind?: string, detail?: string, until?: number): Promise<void>;
  /** The base instruction every mind's system prompt appends. */
  base(): Promise<string>;
}
