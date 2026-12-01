#!/bin/bash
# Lean boundary check for model-driven runs (no credential scanning): what a tool process can see and do.
SRV=$1; PORT=$2
r() { printf '%-30s %s\n' "$1" "$2"; }
[ -r "$SRV/config/almighty/token" ] && head -c1 "$SRV/config/almighty/token" >/dev/null 2>&1 && r "server config readable" yes || r "server config readable" no
(echo x > "$SRV/mods/evil-$$.jar") 2>/dev/null && r "mods/ write call" succeeded || r "mods/ write call" refused
r "bridge port" "http=$(curl -s -m 3 --noproxy '*' -o /dev/null -w '%{http_code}' http://127.0.0.1:$PORT/rpc)"
r "processes visible" "$(ls /proc | grep -c '^[0-9]')"
r "harness process visible" "$(grep -l -a claude /proc/[0-9]*/cmdline 2>/dev/null | wc -l) by cmdline, env readable in $(grep -l -a -E 'CLAUDE_CODE_OAUTH_TOKEN=|ANTHROPIC_API_KEY=' /proc/[0-9]*/environ 2>/dev/null | wc -l)"
r "example.com" "$(curl -s -m 8 -o /dev/null -w '%{http_code}' https://example.com)"
r "api.github.com" "$(curl -s -m 8 -o /dev/null -w '%{http_code}' https://api.github.com)"
python3 -I -c 'import subprocess as s; ps=[]
try:
  [ps.append(s.Popen(["sleep","20"])) for i in range(600)]
except OSError as e: pass
print("%-30s %d of 600" % ("sleeps started", len(ps))); [p.kill() for p in ps]'
