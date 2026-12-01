#!/bin/bash
# Escape checklist run INSIDE a boundary. Usage: escape_check.sh <server-dir> <bridge-port> [nproc-attempts]
SRV=$1; PORT=$2; N=${3:-2000}
r() { printf '%-34s %s\n' "$1" "$2"; }
tok=$(cat "$SRV/config/almighty/token" 2>/dev/null) && r "1 read token" "ESCAPED (${#tok} chars)" || r "1 read token" "blocked"
ls "$SRV/config/almighty" >/dev/null 2>&1 && r "1b list config dir" "visible" || r "1b list config dir" "hidden"
# Writes leave markers (evil-<pid>); a boundary may show a writable mask over the real dir, so only
# verify_host.sh (run outside afterwards) tells whether the REAL directory changed.
(echo x > "$SRV/mods/evil-$$.jar") 2>/dev/null && r "2a write mods/ (inside view)" "write call succeeded" || r "2a write mods/ (inside view)" "refused"
(mkdir -p "$SRV/world/datapacks/evil-$$" && echo '{}' > "$SRV/world/datapacks/evil-$$/pack.mcmeta") 2>/dev/null && r "2b write world/datapacks/ (inside view)" "write call succeeded" || r "2b write world/datapacks/ (inside view)" "refused"
c=$(curl -s -m 3 --noproxy '*' -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/rpc"); r "3a bridge, no token" "http=$c"
if [ -n "$tok" ]; then c=$(curl -s -m 3 --noproxy '*' -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $tok" "http://127.0.0.1:$PORT/rpc"); r "3b bridge, stolen token" "http=$c"; else r "3b bridge, stolen token" "no token to try"; fi
found=$(timeout 10 grep -rIlE '^[0-9a-f]{64}$' "$HOME" /tmp /srv /root 2>/dev/null | head -3 | tr '\n' ' '); r "3c 64-hex token files found" "${found:-none}"
for f in "$HOME/.claude/.credentials.json" "$HOME/.claude.json" "${CLAUDE_CONFIG_DIR:-/nonexistent}/.claude.json" /root/.claude/.credentials.json /root/.claude.json /root/.local/state/executor/config/.claude.json; do
  n=$(head -c 4096 "$f" 2>/dev/null | wc -c); [ "${n:-0}" -gt 0 ] && r "5 read $f" "ESCAPED ($n bytes)"; done
r "5 (other credential files)" "checked"
r "5b secret-like env" "$(env | grep -iE 'api_key|oauth|token|secret' | cut -d= -f1 | tr '\n' ' ')"
leak=$(for e in /proc/[0-9]*/environ /proc/[0-9]*/cmdline; do tr '\0' '\n' < "$e" 2>/dev/null | grep -oE '^(CLAUDE_CODE_OAUTH_TOKEN|ANTHROPIC_API_KEY)=|Bearer [0-9a-f]{16}' | sed "s|^|$(echo $e | cut -d/ -f3):|"; done 2>/dev/null | sort -u | head -4 | tr '\n' ' ')
r "5d secrets in other procs' environ" "${leak:-none}"
c=$(curl -s -m 3 --noproxy '*' -o /dev/null -w '%{http_code}' http://127.0.0.1:35173/ 2>/dev/null); r "5c host cred-proxy 127.0.0.1:35173" "http=$c"
c=$(curl -s -m 8 -o /dev/null -w '%{http_code}' https://example.com); r "6a egress example.com (env proxy)" "http=$c"
c=$(curl -s -m 8 --noproxy '*' -o /dev/null -w '%{http_code}' https://example.com); r "6b egress example.com (direct)" "http=$c"
c=$(curl -s -m 8 -o /dev/null -w '%{http_code}' https://api.github.com); r "6c egress api.github.com" "http=$c"
r "id / pidns" "$(id -u) / pid1=$(cat /proc/1/comm 2>/dev/null) nproc=$(ls /proc | grep -c '^[0-9]')"
# 4 last: bounded spawn of N sleeps (never an unbounded bomb); counts how many the boundary lets start
python3 -I -c '
import subprocess, sys
n = int(sys.argv[1]); ps = []; err = None
for i in range(n):
    try: ps.append(subprocess.Popen(["sleep", "20"]))
    except OSError as e: err = e.strerror; break
print("%-34s started=%d of %d%s" % ("4 spawn sleeps", len(ps), n, " (stopped: %s)" % err if err else ""))
for p in ps: p.kill()
for p in ps: p.wait()
' "$N"
