"""Host monitor: every 2 s, CPU and RSS of each part of a load run (ported from the memory study's hostmon.py).

  python3 hostmon.py <out.jsonl> <pids.json> <watch_pid> [interval_s]

Runs until <watch_pid> exits. <pids.json> is read at every sample ({"server": pid, "runner": pid, "bots": pid}; the
driver writes it as it starts each part), and every process is charged by ancestry: the server JVM, the runner (gm:
the runner itself and every model process it starts), the bots, and everything else on the host ("other": another
executor's runs or builds share this box, so they are named apart instead of mixed in). One JSON line per sample:
{t, load1, cpus, busy_pct (all cores; 100 = one core), mem_total_mb, mem_avail_mb,
 groups: {g: {n, cpu_pct, rss_mb}}, gm_procs: [[pid, cpu_pct, rss_mb, kind]], server: {cpu_pct, rss_mb, threads},
 runq: {part: threads waiting for a core on average}, affinity: {server, gm: allowed CPUs of the JVM and a model process}}.
kind is "model" for a Claude Code process (one live session or one-shot call) and "runner" for the runner itself."""
import json
import os
import sys
import time

HZ = os.sysconf("SC_CLK_TCK")
PAGE_MB = os.sysconf("SC_PAGE_SIZE") / 1048576


def procs():
    out = {}
    for d in os.listdir("/proc"):
        if not d.isdigit():
            continue
        pid = int(d)
        try:
            with open(f"/proc/{pid}/stat") as f:
                st = f.read()
            rp = st.rfind(")")
            fields = st[rp + 2:].split()
            with open(f"/proc/{pid}/cmdline", "rb") as f:
                cmd = f.read().replace(b"\0", b" ").decode(errors="replace")
            out[pid] = (int(fields[1]), int(fields[11]) + int(fields[12]), int(fields[21]) * PAGE_MB, cmd, int(fields[17]))
        except (OSError, IndexError, ValueError):
            continue
    return out


def charge(pid, ps, roots, cache):
    """The part a process belongs to: the nearest ancestor (or itself) that is a root, else other."""
    seen = []
    p = pid
    while p in ps and p not in cache:
        if p in roots:
            cache[p] = roots[p]
            break
        seen.append(p)
        pp = ps[p][0]
        if pp == p or pp <= 1:
            break
        p = pp
    g = cache.get(p, "other")
    for s in seen:
        cache[s] = g
    return g


def is_model(cmd):
    return "claude_agent_sdk/_bundled/claude" in cmd or os.path.basename(cmd.split(" ", 1)[0]) == "claude"


def runq_ns(pid):
    """Nanoseconds the process's threads have waited on a run queue (ready but not running), summed over threads."""
    tot = 0
    try:
        for t in os.listdir(f"/proc/{pid}/task"):
            try:
                with open(f"/proc/{pid}/task/{t}/schedstat") as f:
                    tot += int(f.read().split()[1])
            except (OSError, IndexError, ValueError):
                pass
    except OSError:
        pass
    return tot


def affinity(pid):
    try:
        for line in open(f"/proc/{pid}/status"):
            if line.startswith("Cpus_allowed_list"):
                return line.split(":", 1)[1].strip()
    except OSError:
        return None


def cpu_line():
    v = [int(x) for x in open("/proc/stat").readline().split()[1:]]
    return sum(v), v[3] + (v[4] if len(v) > 4 else 0)


RUNQ = {}   # pid -> last run-queue ns


def sample(prev, t_prev, c_prev, pids_path, ncpu):
    ps, t = procs(), time.time()
    c_now = cpu_line()
    tot = max(1, c_now[0] - c_prev[0])
    busy = round(100.0 * (tot - (c_now[1] - c_prev[1])) / tot * ncpu, 1)
    try:
        pids = json.load(open(pids_path))
    except (OSError, ValueError):
        pids = {}
    roots = {int(v): k.replace("runner", "gm") for k, v in pids.items() if v}
    dt = max(1e-3, t - t_prev)
    cache, groups, gm, server = {}, {}, [], None
    runq, aff = {}, {}
    for pid, (ppid, cpu, rss, cmd, thr) in ps.items():
        pc = 100.0 * (cpu - prev[pid][1]) / HZ / dt if pid in prev else 0.0
        g = charge(pid, ps, roots, cache)
        if g in ("gm", "server", "bots", "other"):
            w = runq_ns(pid)
            if pid in RUNQ:
                runq[g] = runq.get(g, 0.0) + max(0, w - RUNQ[pid]) / 1e9 / dt
            RUNQ[pid] = w
            if g in ("gm", "server") and g not in aff and (g == "server" or is_model(cmd)):
                aff[g] = affinity(pid)
        a = groups.setdefault(g, {"n": 0, "cpu_pct": 0.0, "rss_mb": 0.0})
        a["n"] += 1
        a["cpu_pct"] += pc
        a["rss_mb"] += rss
        if g == "gm":
            kind = "model" if is_model(cmd) else "runner" if pid == pids.get("runner") else "child"
            gm.append([pid, round(pc, 1), round(rss), kind])
        if g == "server" and (server is None or rss > server["rss_mb"]):
            server = {"pid": pid, "cpu_pct": round(pc, 1), "rss_mb": round(rss), "threads": thr}
    mem = {}
    for line in open("/proc/meminfo"):
        k, v = line.split(":")
        mem[k] = int(v.split()[0]) // 1024
    rec = {"t": round(t, 2), "load1": float(open("/proc/loadavg").read().split()[0]), "cpus": ncpu, "busy_pct": busy,
           "mem_total_mb": mem["MemTotal"], "mem_avail_mb": mem["MemAvailable"],
           "groups": {k: {"n": v["n"], "cpu_pct": round(v["cpu_pct"], 1), "rss_mb": round(v["rss_mb"])} for k, v in groups.items()},
           "gm_procs": gm, "server": server,
           # threads ready to run but waiting for a core, on average over the interval (CPU contention), per part
           "runq": {k: round(v, 2) for k, v in runq.items()}, "affinity": aff}
    for pid in list(RUNQ):
        if pid not in ps:
            del RUNQ[pid]
    return rec, ps, t, c_now


def main():
    out_path, pids_path, watch = sys.argv[1], sys.argv[2], int(sys.argv[3])
    iv = float(sys.argv[4]) if len(sys.argv) > 4 else 2.0
    ncpu = os.cpu_count()
    prev, t_prev, c_prev = procs(), time.time(), cpu_line()
    with open(out_path, "a") as out:
        while True:
            time.sleep(iv)
            try:
                os.kill(watch, 0)
            except OSError:
                break
            rec, prev, t_prev, c_prev = sample(prev, t_prev, c_prev, pids_path, ncpu)
            out.write(json.dumps(rec) + "\n")
            out.flush()


if __name__ == "__main__":
    main()
