// The folders of closed minds: each goes once its box has ended, and Claude Code's transcripts in it are kept for a while.
import fs from 'node:fs';
import path from 'node:path';
import { boxProcesses } from './box.js';
import { mindDirs } from './box-spec.js';
import type { Store } from './state.js';

/** Removes a folder a box wrote, whatever permissions it left on the folders inside; links are not followed. */
function removeTree(dir: string) {
  const open = (d: string) => {
    if (!fs.lstatSync(d, { throwIfNoEntry: false })?.isDirectory()) return;
    fs.chmodSync(d, 0o700);
    for (const e of fs.readdirSync(d, { withFileTypes: true })) if (e.isDirectory()) open(path.join(d, e.name));
  };
  open(dir);
  fs.rmSync(dir, { recursive: true, force: true });
}

export class Folders {
  /** Waited for, or being removed. */
  private going = new Set<string>();
  private timers = new Set<NodeJS.Timeout>();

  /** `days`: how long transcripts are kept. */
  constructor(private store: Store, private now: () => number, private days: number) {}

  /** Removes every mind's folder but these. */
  keepOnly(kept: string[]) {
    let folders: string[] = [];
    try { folders = fs.readdirSync(path.join(this.store.dir, 'minds')); } catch { /* none yet */ }
    for (const f of folders) if (!kept.includes(f)) this.remove(f);
  }

  /** A closed mind's folder goes once nothing of its box runs (the runner ends the box within 3 s); tried for a minute
   * (Windows removes no folder a process still works in), then left to the next start's reconcile. */
  remove(folder: string, tries = 0) {
    if (tries === 0 && this.going.has(folder)) return;
    this.going.add(folder);
    const t = setTimeout(() => {
      this.timers.delete(t);
      const d = mindDirs(this.store.dir, folder);
      try {
        if (boxProcesses(d.root).length) throw new Error('its box still runs');
        this.keepTranscripts(folder, path.join(d.claude, 'projects'));
        removeTree(d.root);
        this.going.delete(folder);
      } catch (e) {   // what could not be kept is not removed
        if (tries < 60) return this.remove(folder, tries + 1);
        this.store.ev('workspace_error', { folder, err: String(e).slice(0, 300) });
      }
    }, 1000);
    this.timers.add(t);
  }

  /** A closed mind's transcripts (Claude Code's `projects` folder) outlive its workspace, so a complaint can be looked
   * into: `transcripts/<mind>.<id>-<closed at>`, which no box reads. The box wrote that folder: a link in its place is not
   * followed. */
  private keepTranscripts(folder: string, from: string) {
    if (!fs.lstatSync(from, { throwIfNoEntry: false })?.isDirectory()) return;
    const kept = path.join(this.store.dir, 'transcripts');
    fs.mkdirSync(kept, { recursive: true, mode: 0o700 });
    const now = new Date(this.now());
    const to = path.join(kept, `${folder}-${now.toISOString().replace(/[:.]/g, '-')}`);
    fs.chmodSync(from, 0o700);   // a folder without write permission cannot move to another parent
    fs.renameSync(from, to);
    fs.utimesSync(to, now, now);   // its age counts from the close
  }

  dropOldTranscripts() {
    const kept = path.join(this.store.dir, 'transcripts');
    let old: string[] = [];
    try { old = fs.readdirSync(kept); } catch { /* none kept yet */ }
    for (const f of old) {
      const dir = path.join(kept, f);
      try {
        if (this.now() - fs.lstatSync(dir).mtimeMs > this.days * 86_400_000) removeTree(dir);
      } catch (e) {
        this.store.ev('transcripts_error', { dir: f, err: String(e).slice(0, 300) });
      }
    }
  }

  close() {
    for (const t of this.timers) clearTimeout(t);
  }
}
