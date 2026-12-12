# Diagnostics: claude3 session (12.12.2026)

See PR body for notes.

| # | Check | Result |
|---|---|---|
| 1 | `claude --version` | 2.1.346 (native, /opt/claude-code/bin/claude) |
| 1 | `claude doctor` | API 200, sign-in 200; 3 warnings: install method `unknown`, `/root/.local/bin/claude` missing, leftover npm install `/opt/node22/bin/claude`; workspace not trusted, so 1 `permissions.allow` entry in `.claude/settings.json` is ignored |
| 1 | `claude auth status` | loggedIn true, `oauth_token`, firstParty |
| 2 | Repo skills | gametest, store-pages, trial-server listed; **release** present on disk but hidden (`disable-model-invocation: true`, by design, user-invocable only) |
| 2 | Reviewer agent | present (`.claude/agents/reviewer.md`, offered as subagent type) |
| 2 | laptop-agents:delegate-agents, minecraft:game-servers, incoming:deep-debug | **absent** (synced plugins folder is empty) |
| 2 | `claude plugin list` | built-ins only: agents-md, plugin-authoring, privacy, telemetry (enabled), you-should-know (disabled) |
| 3 | `claude plugin validate .claude` | passed |
| 3 | `claude plugin validate plugin/almighty` | passed; 2 directory warnings: no icon, no `privacyPolicyUrl` |
| 4 | MCP / connectors | `claude-code-remote` only; `claude mcp list`: none configured (no `almighty`, no GitHub MCP) |
| 5 | Environment | `Default` (personal), network **unrestricted**, no setup script, no env vars, no network secrets |
| 5 | java | OpenJDK 21.0.13.1 only (no 25 in /usr/lib/jvm) |
| 5 | `./gradlew --version` | Gradle 9.9.3, Kotlin 2.4.21, launcher JVM 21 |
| 5 | python3 / uv / gh | 3.13.18 / 0.11.32 / 2.89.0 |
| 5 | `gh api repos/zentixua/almighty` | works, admin/push true |
| 5 | git push to this branch | works (receipt pushed; `--dry-run` up to date) |
| 6 | child `claude -p "/context"` | **works** (child has a credential): Skills 6.1k tokens, Memory files 5k (AGENTS.md 5k, CLAUDE.md 16) |

**Skills in my own listing (names):** session-start-hook, gametest, store-pages, trial-server, dataviz, artifact-design, artifact-diagramming, artifact-capabilities, update-config, keybindings-help, code-review, simplify, fewer-permission-prompts, loop, claude-api, workflow-authoring, run, plugin-authoring, init, security-review, anthropic-skills: xlsx, pptx, docx, artifact-emulator, built-in-browser, chrome-browser, computer-use, deep-research, docs, google-workspace, import-memory, morning, pdf, skill-creator.

**Environment variable names** (values not read; excerpt of the relevant ones): ANTHROPIC_BASE_URL, GH_TOKEN, GITHUB_TOKEN, HTTPS_PROXY/NO_PROXY, JAVA_HOME, JAVA_TOOL_OPTIONS, NODE_EXTRA_CA_CERTS, SSL_CERT_FILE, PLAYWRIGHT_BROWSERS_PATH, DISABLE_AUTOUPDATER, SKIP_PLUGIN_MARKETPLACE, CLAUDE_CODE_* (session, remote, sync), CCR_* (proxy, auto mode), CLOUDSDK_*, AWS_*. Full name list collected; none set by the environment itself.

