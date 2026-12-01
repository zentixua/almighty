"""Start latency and RSS of a claude -p run. Usage: measure.py <label> -- <cmd...>
Prints: first stdout byte (s), result event (s), total (s), peak RSS of the 'claude' process and of the whole tree (MB),
cost. The command must print stream-json (claude -p ... --output-format stream-json --verbose)."""
import json, os, subprocess, sys, threading, time
label = sys.argv[1]; cmd = sys.argv[sys.argv.index("--") + 1:]
def tree(root):
    kids = {}
    for p in os.listdir("/proc"):
        if p.isdigit():
            try:
                st = open(f"/proc/{p}/stat").read(); ppid = int(st.rsplit(")", 1)[1].split()[1]); kids.setdefault(ppid, []).append(int(p))
            except (OSError, ValueError, IndexError): pass
    out, todo = [], [root]
    while todo:
        p = todo.pop(); out.append(p); todo += kids.get(p, [])
    return out
def rss(p):
    try:
        comm = open(f"/proc/{p}/comm").read().strip()
        for l in open(f"/proc/{p}/status"):
            if l.startswith("VmRSS:"): return comm, int(l.split()[1]) / 1024
    except OSError: pass
    return None, 0.0
t0 = time.monotonic(); pr = subprocess.Popen(cmd, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL, stderr=open(os.environ.get("MEASURE_ERR", os.devnull), "a"))
peak = {"claude": 0.0, "tree": 0.0}; done = False
def sample():
    while not done:
        vals = [rss(p) for p in tree(pr.pid)]
        peak["claude"] = max(peak["claude"], sum(v for c, v in vals if c and c.startswith("claude")))
        peak["tree"] = max(peak["tree"], sum(v for c, v in vals)); time.sleep(0.05)
th = threading.Thread(target=sample, daemon=True); th.start()
first = res = None; cost = None
for line in pr.stdout:
    now = time.monotonic() - t0
    if first is None: first = now
    try: ev = json.loads(line)
    except ValueError: continue
    if ev.get("type") == "result": res = now; cost = ev.get("total_cost_usd")
pr.wait(); total = time.monotonic() - t0; done = True; th.join()
print(json.dumps({"label": label, "first_s": round(first or -1, 2), "result_s": round(res or -1, 2), "total_s": round(total, 2),
                  "claude_rss_mb": round(peak["claude"]), "tree_rss_mb": round(peak["tree"]), "cost": cost}))
