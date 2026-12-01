#!/bin/bash
# 3 runs each of "say ok" and a one-Bash-call turn: no boundary, (i) Claude Code sandbox, (ii) workshop, (i)+(ii).
# Usage (as root, from /tmp/q9/tools): CLAUDE_CODE_OAUTH_TOKEN=... measure_matrix.sh > results.jsonl
export UPSTREAM=${UPSTREAM:-127.0.0.1:35173} ALLOW=api.anthropic.com,example.com
C=(--model haiku --tools Bash,Read,Write --setting-sources "" --output-format stream-json --verbose)
for prompt in "say ok" "Run the Bash command: echo hi. Reply with its output only."; do
  pk=$([ "$prompt" = "say ok" ] && echo sayok || echo bash1)
  for i in 1 2 3; do
    (cd /tmp/q9/ws-i/work && python3 /tmp/q9/tools/measure.py "none/$pk" -- claude -p "$prompt" "${C[@]}" --permission-mode bypassPermissions)
    (cd /tmp/q9/ws-i/work && python3 /tmp/q9/tools/measure.py "i/$pk" -- claude -p "$prompt" "${C[@]}" --permission-mode dontAsk --settings /tmp/q9/tools/sandbox_settings.json)
    python3 /tmp/q9/tools/measure.py "ii/$pk" -- env WS_ENV=CLAUDE_CODE_OAUTH_TOKEN=$CLAUDE_CODE_OAUTH_TOKEN /tmp/q9/tools/workshop.sh /tmp/q9/srv /tmp/q9/ws 25599 -- claude -p "$prompt" "${C[@]}" --permission-mode bypassPermissions
    python3 /tmp/q9/tools/measure.py "i+ii/$pk" -- env WS_ENV=CLAUDE_CODE_OAUTH_TOKEN=$CLAUDE_CODE_OAUTH_TOKEN /tmp/q9/tools/workshop.sh /tmp/q9/srv /tmp/q9/ws 25599 -- claude -p "$prompt" "${C[@]}" --permission-mode dontAsk --settings /tmp/tools/sandbox_settings_ws.json
  done
done
