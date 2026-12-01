#!/bin/sh
# The same boundary without root: a transient unit on the owner's user manager (needs a running user manager, i.e.
# a login session or `loginctl enable-linger <user>`, and unprivileged user namespaces for the Protect*/Private*
# options; TasksMax/MemoryMax need the pids and memory controllers delegated to user@.service, systemd >= 244 default).
# DynamicUser= and IPAddressDeny= do not apply on a user manager: run it as a dedicated login user instead
# (useradd almighty-gm, once) and keep egress on the allow-list proxy (PrivateNetwork + a unix socket is the strict form).
SRV=${SRV:-/srv/minecraft}
exec systemd-run --user --unit=almighty-gm --collect --same-dir \
  -p ProtectSystem=strict -p ProtectHome=read-only -p "InaccessiblePaths=-$SRV" \
  -p PrivateTmp=yes -p NoNewPrivileges=yes -p RestrictSUIDSGID=yes -p LockPersonality=yes \
  -p TasksMax=512 -p MemoryHigh=10G -p MemoryMax=12G -p CPUQuota=300% -p OOMScoreAdjust=1000 \
  -p "ReadWritePaths=$HOME/.local/state/almighty-gm" \
  -E HTTPS_PROXY=http://127.0.0.1:3128 -E CLAUDE_CONFIG_DIR="$HOME/.local/state/almighty-gm/claude" \
  uv run "$HOME/almighty/mcp/gm/runner/runner.py" --config "$HOME/.config/almighty/runner.toml"
