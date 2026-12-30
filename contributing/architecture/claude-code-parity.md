# The GM host against full Claude Code

A mind is a stock Claude Code session, and the rule for it is: **everything is on; each thing switched off is written
here with its reason; what is new in the Agent SDK is looked at every week.** This page is that list. How the host
works: [harness](harness.md).

Compared: Agent SDK **0.3.358**, Claude Code **2.1.358** (24.12.2026), with the host of PR #781. "Seen" means read from a
run of that Claude Code against a fake model endpoint, with the host's own options. **Planned** marks what the host
should do and does not do yet; the row is rewritten when the change lands.

## What is off, and why

| Off | Where | Why | Evidence |
|---|---|---|---|
| `CronCreate`, `CronDelete`, `CronList` and `/loop` (`CLAUDE_CODE_DISABLE_CRON`), `ScheduleWakeup` | every mind | A timer in the process is invisible to the owner, has no undo and does not fire while the mind is parked; a mod rule is listed, undoable and outlives the process. `ScheduleWakeup` is denied by name: the variable leaves it | [Scheduled tasks](https://code.claude.com/docs/en/scheduled-tasks); seen |
| `RemoteTrigger`, `Artifact`, `SendUserFile`, `PushNotification`, the `schedule` skill, `Agent` with `isolation: "remote"` (a worktree is on) | every mind | They act on the owner's claude.ai account, app or desktop, not on the world | [Tools reference](https://code.claude.com/docs/en/tools-reference) |
| `AskUserQuestion`, and every prompt surface (`canUseTool`, `onElicitation`, `onUserDialog`; `permissionPrompts: 'none'`) | every mind | Nobody sits at a prompt: people are reached with `say`, and what is allowed is the rights table's to say | `sdk.d.ts`, `permissionPrompts` |
| Every built-in tool but `Agent`, `SendMessage`, `Skill`, `TaskStop` (and `WebSearch` with `web`) | a mind without `workspace` | An allow list on purpose: a new default tool that touches the machine must not reach a mind before someone has looked at it. The price is that a harmless new tool is missed too, so the weekly look sorts each one. `Workflow` stays out: it runs a script inside Claude Code's own process, which is what these minds must not do on the owner's machine, and it can spend a lot at once | `toolOptions`; seen |
| `WebFetch`, `WebSearch` | a mind without `web` | The right is not given; `WebSearch` runs at the provider, so only the tool list can stop it | [Tools reference](https://code.claude.com/docs/en/tools-reference#websearch-tool-behavior) |
| Settings files, `CLAUDE.md`, user skills, hooks and MCP servers (`settingSources: []`) | every mind | Unboxed they are the owner's own, written for their coding; in a box the only ones would be the mind's, and what must last belongs in the world. Managed settings still apply | [What `settingSources` controls](https://code.claude.com/docs/en/agent-sdk/claude-code-features#control-filesystem-settings-with-settingsources) |
| Auto memory (`CLAUDE_CODE_DISABLE_AUTO_MEMORY`) | every mind | It would keep, beside the mod's notes, a second memory that the owner does not see, that no undo reaches and that goes with the mind's folder. It also needs `Write`, and adds about 2 KB to the system prompt | [Claude Code features](https://code.claude.com/docs/en/agent-sdk/claude-code-features#what-settingsources-does-not-control); seen |
| Telemetry, error reports, update checks, session naming **and feature flags** (`CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC`) | a box | A box talks to the model, the bridge and what `web` allows. Feature flags go with it, so a box also lacks what they switch on: MCP tasks, skills and events from MCP servers, channels, the (deprecated) advisor, and three request betas. No tool is lost | [Features that need feature-flag fetching](https://code.claude.com/docs/en/env-vars#features-that-need-feature-flag-fetching); seen |
| The owner's `CLAUDE_CODE_EFFORT_LEVEL` | unboxed | It would override the effort of every mind and subagent; a box never gets it | [Environment variables](https://code.claude.com/docs/en/env-vars) |
| Claude Code's default effort (`effort: "low"` instead) | every mind the mod names no effort for | A conversation is answered within seconds; long work goes to subagents, which have their own. The owner's setting | [host settings](../../docs/reference/gm-host.md) |
| Recording the system prompt (`snapshot: false`) | every mind | Recorded, a new brief or base would be ignored until a compaction | `sdk.d.ts`, `systemPrompt` |
| The plugin's own MCP server (`skipMcpDiscovery`) | every mind | The host connects the bridge itself, with the mind's token | `sdk.d.ts`, `SdkPluginConfig` |
| Automatic compaction as the first to run (it stays as the last resort) | every mind | It runs inside a turn, and a person's line waits for all of it, `priority: now` included; the host's `/compact` runs between turns and gives way | seen: a line sent 1 s into a 5 s compaction was read when it ended |
| Permission checks (`bypassPermissions`), Claude Code's command sandbox (`sandbox`) | a mind with the full toolset | The box holds the whole process, not only its shell commands. Unboxed, `isolation = "none"` is the owner's choice for minds with `engine` | [Secure deployment](https://code.claude.com/docs/en/agent-sdk/secure-deployment) |
| File checkpoints (`enableFileCheckpointing`) | every mind | They cover files in a scratch folder; the world has the mod's undo | `sdk.d.ts` |
| `maxBudgetUsd`, `taskBudget`, `maxTurns` | every mind | They cap one session; the owner's cap is per hour over all minds, and a mind's own is the mod's | `sdk.d.ts` |
| `CLAUDE_CODE_RETRY_WATCHDOG` | every mind | It would wait out a limit silently inside a turn; the host stops new turns of all minds and tells people when the limit lifts | [Retry behavior](https://code.claude.com/docs/en/errors#tune-retry-behavior) |
| Fine-grained tool streaming in a box (off behind any custom endpoint; `CLAUDE_CODE_ENABLE_FINE_GRAINED_TOOL_STREAMING`) | a box | It only shows a long tool input earlier, and nobody watches: too little for another switch | [Gateway protocol](https://code.claude.com/docs/en/llm-gateway-protocol) |
| The one-hour prompt cache for an owner who pays by key | every mind | Claude Code's default: it saves after pauses and costs more on writes, so it is the owner's own setting (`CLAUDE_CODE_PROMPT_CACHE_TTL`, boxes included) | [Prompt caching](https://code.claude.com/docs/en/prompt-caching) |
| `CLAUDE_CODE_EXTRA_BODY` | a box | It can hold a secret, and only the box's Claude Code could add it | `box.ts`, `ownerEnv` |
| `perTaskStopAffordance` | every mind | With it an interrupt spares subagents; `/gm stop` must end them | seen |
| Agent teams, Code Mode, MCP events, advisor | every mind | Experimental or deprecated, and off in Claude Code too | [Environment variables](https://code.claude.com/docs/en/env-vars) |
| `ListAgents`, messages from other Claude Code sessions (`crossSessionInbound: refuse`), MCP servers other than the bridge (`strictMcpConfig`); `SendMessage` goes to a mind's own subagents only | every mind | Minds reach each other through the mod, where rights, audit and undo apply | [Cross-session messaging](https://code.claude.com/docs/en/cross-session-messaging); `engine.test.ts` |
| Claude Code's own syntax in what people and notes say | every mind | Their words are words (`client_composed`); the host's `/compact` is the one message with syntax | `sdk.d.ts`, `SDKUserMessage`; `engine.test.ts` |
| Partial messages, hook events, prompt suggestions, subagent text | every mind | Output for a screen; the host has none | `sdk.d.ts` |
| Progress summaries of subagents (`agentProgressSummaries`) | every mind | Every 30 s of a working subagent they send one more request with its whole context, on its own model: about 11% to 44% more for a `worker` ($0.30 to $0.98 per 10 minutes at 30k to 200k tokens of context). `/gm who` shows what each task was started for, which costs nothing | requests seen; costs calculated at Opus 5.6 prices (12.2026) for a step every 5 to 15 s, 1,200 tokens of tool result and 400 of output a step |

`CLAUDE_CODE_HOST_SCHEDULED_RUN=1` switches nothing off. It lets the host declare a note as a scheduled run, which
Claude Code then frames as "not typed live by the user". It needs a session of its own: the host drops `CLAUDECODE` and
`CLAUDE_CODE_CHILD_SESSION`, which a Claude Code shell sets (`engine.test.ts`).

## What a host application has to do itself

Claude Code's engine offers these; an application (the terminal, Claude Desktop, this host) has to use them.

| Part of the application | Here |
|---|---|
| Hand over a message while a turn runs (`priority`), move work aside for it (`backgroundTasks`) | yes |
| Interrupt a turn, stop background tasks (`interrupt`, `stopTask`) | yes: an interrupt ends subagents but not background shells, so both are needed |
| Mark text the person did not type into Claude Code (`client_composed`) | yes |
| Say who speaks (`origin`) | yes: people as `human`, notes as scheduled runs |
| Declare a tool's long results, which are otherwise saved to a file over 50,000 characters (`anthropic/maxResultSizeChars`) | yes, in the mod, for `view` and `file` (`mcp/Tools.LONG_RESULTS`) |
| Know what became of each message | yes: `command_lifecycle`, sent and announced but not in the SDK's types; `engine.test.ts` fails if it goes |
| Know whether a session works or rests | yes: `session_state_changed` |
| Show the provider's limits and failures | yes: `api_retry` from the first retry, `rate_limit_event`, a refused account, a missing model |
| Name a backup model for an overloaded or missing one (`fallbackModel`) | yes: Sonnet, never a weaker one; none for a mind on Sonnet |
| Change model, effort and MCP connection in a running session (`setModel`, `applyFlagSettings`, `reconnectMcpServer`, `setMcpServers`) | yes |
| Keep, resume and name sessions | yes: a session bears its mind's name |
| Go on after a crash | the unanswered line is handed over again; planned: Claude Code's own continuation |
| Compact at a chosen size, between turns | yes for minds; the `worker` subagent by itself at 120,000 tokens (`autoCompactWindow`) |
| Pass the owner's model settings on | yes, into a box too: the settings for models and requests, and the relay's key as the kind of credential the owner has (a subscription keeps its one-hour cache and its limits' reset times) |
| Show running subagents' progress | what each was started for, in `/gm who` |
| Side questions, rewinding, forks, diffs, previews, attachments, voice, session lists | no: they serve a person at a screen |

## The weekly look

1. `cd mcp/gm/host && npm ci && npm run parity` reads the newest published SDK and lists each option, method, message,
   field, hook, tool and function without a verdict in `parity.toml`, and each verdict whose name is gone. It only
   reports: no build or update waits for it. Then see what changed in the names already judged, and in what the types do
   not hold (environment variables, defaults), since the version above:

   ```sh
   old=0.3.358; new=$(npm view @anthropic-ai/claude-agent-sdk version); cd "$(mktemp -d)"
   for v in $old $new; do
     npm pack --silent @anthropic-ai/claude-agent-sdk@$v; mkdir $v; tar xzf anthropic-ai-claude-agent-sdk-$v.tgz -C $v
   done
   diff -U3 $old/package/sdk.d.ts $new/package/sdk.d.ts; diff -U3 $old/package/sdk-tools.d.ts $new/package/sdk-tools.d.ts
   raw=https://raw.githubusercontent.com/anthropics
   curl -sS $raw/claude-agent-sdk-typescript/main/CHANGELOG.md | sed "/^## $old\$/,\$d"
   curl -sS $raw/claude-code/main/CHANGELOG.md | sed "/^## 2.1.${old##*.}\$/,\$d"
   ```

2. Give each new name one verdict in `parity.toml`: **on**, **off** (with a row above, its reason and evidence, when a
   reader should know), **not relevant** or **planned**; a new variable or default needs only the row. Where the host has
   code for what Claude Code now does, that code goes.
   Ask of each: does the host have to use it itself? Can a player gain a right through it?
3. A new default tool reaches minds with the full toolset by itself. Decide whether the others get it (`BRIDGE_TOOLS`).
4. When a text is unclear, run it: `ANTHROPIC_BASE_URL` pointed at a local fake endpoint shows the real tools
   (`system/init`), the prompt and the messages, and costs nothing.
5. Do what is **on**, or takes our code out, by an ordinary PR; ask Artem first when it changes how the game master
   behaves in a large way. Update the version and the rows here and in `parity.toml` in the same PR.
