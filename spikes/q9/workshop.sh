#!/bin/bash
# Run a command inside the workshop boundary (emulates a hardened transient systemd unit with bwrap + cgroup v1 +
# a separate OS user). Usage: workshop.sh <server-dir> <workshop-dir> <bridge-port> -- <cmd...>
# Env: WS_UID (65534), PIDS_MAX (256), MEM_MAX (2G), ALLOW (api.anthropic.com), UPSTREAM (host:port of a parent proxy)
set -e
SRV=$1; WS=$2; PORT=$3; shift 4
WS_UID=${WS_UID:-65534}; PIDS_MAX=${PIDS_MAX:-256}; MEM_MAX=${MEM_MAX:-2G}; ALLOW=${ALLOW:-api.anthropic.com}
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$WS/home/.claude" "$WS/run" "$WS/work" "$WS/empty"; chmod 555 "$WS/empty"; chown -R "$WS_UID:$WS_UID" "$WS/home" "$WS/work"; chmod 755 "$WS/run"
# Egress (allow list) and the bridge reach the boundary only as unix sockets (the unit's PrivateNetwork= analogue).
python3 "$HERE/egress_proxy.py" "$WS/run/egress.sock" "$ALLOW" 2>>"$WS/run/egress.log" & EP=$!
socat UNIX-LISTEN:"$WS/run/bridge.sock",fork,mode=666 TCP:127.0.0.1:"$PORT" & BP=$!
trap 'kill $EP $BP 2>/dev/null' EXIT
for i in $(seq 50); do [ -S "$WS/run/egress.sock" ] && [ -S "$WS/run/bridge.sock" ] && break; sleep 0.1; done
# TasksMax= / MemoryMax= analogue: a cgroup v1 pids + memory group (systemd would make a cgroup v2 one).
CG=q9ws.$$; mkdir -p /sys/fs/cgroup/pids/$CG /sys/fs/cgroup/memory/$CG
echo "$PIDS_MAX" > /sys/fs/cgroup/pids/$CG/pids.max
echo "$MEM_MAX" > /sys/fs/cgroup/memory/$CG/memory.limit_in_bytes
CA=${SSL_CERT_FILE:-/etc/ssl/certs/ca-certificates.crt}; cp "$CA" "$WS/run/ca.crt"; chmod 644 "$WS/run/ca.crt"   # the host CA bundle (may sit under an unreadable dir)
set +e
sh -c 'echo $$ > /sys/fs/cgroup/pids/'$CG'/cgroup.procs; echo $$ > /sys/fs/cgroup/memory/'$CG'/cgroup.procs; exec "$@"' sh \
setpriv --reuid="$WS_UID" --regid="$WS_UID" --clear-groups --no-new-privs \
bwrap --die-with-parent --new-session --unshare-all --cap-drop ALL \
  --ro-bind / / --dev /dev --proc /proc --tmpfs /tmp --tmpfs /root --tmpfs /home --tmpfs /run \
  --ro-bind "$WS/empty" "$SRV" \
  --ro-bind "$HERE" /tmp/tools \
  --bind "$WS/home" /tmp/home --bind "$WS/work" /tmp/work --ro-bind "$WS/run" /tmp/run --ro-bind "$WS/run/ca.crt" /tmp/ca.crt --chdir /tmp/work \
  --clearenv --setenv PATH /usr/local/bin:/usr/bin:/bin:/opt/node22/bin --setenv HOME /tmp/home \
  --setenv CLAUDE_CONFIG_DIR /tmp/home/.claude --setenv SSL_CERT_FILE /tmp/ca.crt --setenv NODE_EXTRA_CA_CERTS /tmp/ca.crt \
  --setenv HTTPS_PROXY http://127.0.0.1:3128 --setenv https_proxy http://127.0.0.1:3128 \
  --setenv HTTP_PROXY http://127.0.0.1:3128 --setenv NO_PROXY 127.0.0.1,localhost --setenv no_proxy 127.0.0.1,localhost \
  ${WS_ENV:+--setenv ${WS_ENV%%=*} "${WS_ENV#*=}"} \
  bash -c 'socat TCP-LISTEN:3128,bind=127.0.0.1,fork,reuseaddr UNIX-CONNECT:/tmp/run/egress.sock & \
           socat TCP-LISTEN:'"$PORT"',bind=127.0.0.1,fork,reuseaddr UNIX-CONNECT:/tmp/run/bridge.sock & \
           sleep 0.2; "$@"; rc=$?; kill %1 %2 2>/dev/null; exit $rc' ws "$@"
rc=$?
rmdir /sys/fs/cgroup/pids/$CG /sys/fs/cgroup/memory/$CG 2>/dev/null
exit $rc
