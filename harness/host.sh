#!/bin/sh
cd /home/user/almighty/mcp/gm/host
export ANTHROPIC_BASE_URL=http://127.0.0.1:18080 ANTHROPIC_API_KEY=fake-not-a-key
exec setsid node dist/src/main.js --config /home/gmhost/live/host.toml >> /home/gmhost/live/host.out 2>&1
