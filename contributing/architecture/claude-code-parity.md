# The GM host against full Claude Code

A mind is a stock Claude Code session, trusted to decide for itself how it works
([why, with examples](../../AGENTS.md#the-game-master-is-stock-claude-code)). So **everything is on; each thing switched
off is written here with its reason; what is new in the Agent SDK is looked at every week.** This page is that list. How
the host works: [harness](harness.md).

Compared: Agent SDK **0.3.358**, Claude Code **2.1.358** (24.12.2026), with the host of PR #781. "Seen" means read from a
run of that Claude Code against a fake model endpoint, with the host's own options. **Planned** marks what the host
should do and does not do yet; the row is rewritten when the change lands.

## What is off, and why

| Off | Where | Why | Evidence |
|---|---|---|---|
| `CronCreate`, `CronDelete`, `CronList` and `/loop` (`CLAUDE_CODE_DISABLE_CRON`), `ScheduleWakeup` | every mind | One set before `/gm stop` still fires after the stop was confirmed and starts a turn (seen with both, 2.1.358). It is invisible to the owner, has no undo and does not fire while the mind is parked; a mod rule is listed, undoable and outlives the process. `ScheduleWakeup` is denied by name: the variable leaves it | [Scheduled tasks](https://code.claude.com/docs/en/scheduled-tasks); seen |
| `RemoteTrigger`, `Artifact`, `SendUserFile`, `PushNotification`, the `schedule` skill, `Agent` with `isolation: "remote"` (a worktree is on) | every mind | They act on the owner's claude.ai account, app or desktop, not on the world | [Tools reference](https://code.claude.com/docs/en/tools-reference) |
| `AskUserQuestion`, and every prompt surface (`canUseTool`, `onElicitation`, `onUserDialog`; `permissionPrompts: 'none'`) | every mind | Nobody sits at a prompt: people are reached with `say`, and what is allowed is the rights table's to say | `sdk.d.ts`, `permissionPrompts` |
| Every built-in tool but `Agent`, `SendMessage`, `Skill`, `TaskStop` (and `WebSearch` with `web`) | a mind without `workspace` | An allow list on purpose: a new default tool that touches the machine must not reach a mind before someone has looked at it. The price is that a harmless new tool is missed too, so the weekly look sorts each one. `Workflow` stays out: it runs a script inside Claude Code's own process, which is what these minds must not do on the owner's machine, and it can spend a lot at once | `toolOptions`; seen |
| `WebFetch`, `WebSearch` | a mind without `web` | The right is not given; `WebSearch` runs at the provider, so only the tool list can stop it | [Tools reference](https://code.claude.com/docs/en/tools-reference#websearch-tool-behavior) |
| Settings files, `CLAUDE.md`, user skills, hooks and MCP servers (`settingSources: []`) | every mind | Unboxed they are the owner's own, written for their coding; in a box the only ones would be the mind's, and what must last belongs in the world. Managed settings still apply, and `[claude_code]` in `host.toml` is the owner's way to a mind's settings | [What `settingSources` controls](https://code.claude.com/docs/en/agent-sdk/claude-code-features#control-filesystem-settings-with-settingsources) |
| Auto memory (`CLAUDE_CODE_DISABLE_AUTO_MEMORY`) | every mind | It would keep, beside the mod's notes, a second memory that the owner does not see, that no undo reaches and that goes with the mind's folder. It also needs `Write`, and adds about 2 KB to the system prompt | [Claude Code features](https://code.claude.com/docs/en/agent-sdk/claude-code-features#what-settingsources-does-not-control); seen |
| Telemetry, error reports, update checks, session naming **and feature flags** (`CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC`) | a box | A box talks to the model, the bridge and what `web` allows. Feature flags go with it, so a box also lacks what they switch on: MCP tasks, skills and events from MCP servers, channels, the (deprecated) advisor, and three request betas. No tool is lost | [Features that need feature-flag fetching](https://code.claude.com/docs/en/env-vars#features-that-need-feature-flag-fetching); seen |
| The task list (`TaskCreate`, `TaskGet`, `TaskUpdate`, `TaskList`, `TodoWrite`) | every mind on a newer model | Claude Code's own default: these models work through long tasks without a written list. The owner turns it on with `CLAUDE_CODE_ENABLE_TODO_TOOLS=1`, boxed or not; a mind without the full toolset gets the tools by name then | [Todo tracking](https://code.claude.com/docs/en/agent-sdk/todo-tracking#model-availability); `engine.test.ts` |
| Keys of `[claude_code]` that the host keeps: `env` and credential helpers, `permissions`, `sandbox`, hooks, messages from other sessions, upload to claude.ai, MCP lists, plugins, `agent`, auto memory, `effortLevel` | every mind | Each has its reason beside it in `claude-code.ts` (`HOST_KEYS`), told to an owner who sets one | `config.test.ts` |
| The owner's `CLAUDE_CODE_EFFORT_LEVEL` | unboxed | It would override the effort of every mind and subagent; a box never gets it | [Environment variables](https://code.claude.com/docs/en/env-vars) |
| Claude Code's default effort (`effort: "low"` instead) | every mind the mod names no effort for | A conversation is answered within seconds; long work goes to subagents, which have their own. The owner's setting | [host settings](../../docs/reference/gm-host.md) |
| Recording the system prompt (`snapshot: false`) | every mind | Recorded, a new brief or base would be ignored until a compaction | `sdk.d.ts`, `systemPrompt` |
| The plugin's own MCP server (`skipMcpDiscovery`) | every mind | The host connects the bridge itself, with the mind's token | `sdk.d.ts`, `SdkPluginConfig` |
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
| Claude Code's own syntax in what people and notes say | every mind | Their words are words (`client_composed`) | `sdk.d.ts`, `SDKUserMessage`; `engine.test.ts` |
| Partial messages, hook events, prompt suggestions, subagent text | every mind | Output for a screen; the host has none | `sdk.d.ts` |
| Progress summaries of subagents (`agentProgressSummaries`) | every mind | Every 30 s of a working subagent they send one more request with its whole context, on its own model: about 11% to 44% more for a `worker` ($0.30 to $0.98 per 10 minutes at 30k to 200k tokens of context). `/gm who` shows what each task was started for, which costs nothing | requests seen; costs calculated at Opus 5.6 prices (12.2026) for a step every 5 to 15 s, 1,200 tokens of tool result and 400 of output a step |

`CLAUDE_CODE_HOST_SCHEDULED_RUN=1` switches nothing off. It lets the host declare a note as a scheduled run, which
Claude Code then frames as "not typed live by the user". It needs a session of its own: the host drops `CLAUDECODE` and
`CLAUDE_CODE_CHILD_SESSION`, which a Claude Code shell sets (`engine.test.ts`).

## What a host application has to do itself

Claude Code's engine offers these; an application (the terminal, Claude Desktop, this host) has to use them.

| Part of the application | Here |
|---|---|
| Hand over a message while a turn runs (`priority: next`) | yes: it waits in Claude Code's own queue and is read at the turn's next step. Not `priority: now`: it cuts the turn, with the answer being written and the result of a running call (seen, 2.1.358). A subagent reads its mind's `SendMessage` the same way, when its running call ends |
| Keep the conversation free while work runs | Claude Code's own background subagents: the base instruction tells a mind why work goes to one; which kind is its choice. Only the mind speaks: a helper's `say` is refused (`Subscopes.stamp`), and its report goes to the mind. A line still waits for the step that runs |
| Interrupt a turn, stop background tasks (`interrupt`, `stopTask`) | yes: an interrupt ends subagents but not background shells, so both are needed |
| Mark text the person did not type into Claude Code (`client_composed`) | yes |
| Say who speaks (`origin`) | yes: people as `human`, notes as scheduled runs |
| Declare a tool's long results, which are otherwise saved to a file over 50,000 characters (`anthropic/maxResultSizeChars`) | yes, in the mod, for `view` and `file` (`mcp/Tools.LONG_RESULTS`) |
| Join lines sent close together | yes, the host (`gathered`): Claude Code answers two lines sent at once in two turns, each with an answer of its own (seen, 2.1.358). `[minds] quiet_s` and the one reply for both rest on it |
| Know what became of each message | yes: `command_lifecycle`, sent and announced but not in the SDK's types; `engine.test.ts` fails if it goes |
| Know whether a session works or rests | yes: `session_state_changed` |
| Show the provider's limits and failures | yes: `api_retry` from the first retry, `rate_limit_event`, a refused account, a missing model |
| Name a backup model for an overloaded or missing one (`fallbackModel`) | yes: the owner's `fallbackModel`, Sonnet, then Opus by default: Claude Code itself passes over the mind's own model in the chain, so a mind on either has one |
| Change model, effort and MCP connection in a running session (`setModel`, `applyFlagSettings`, `reconnectMcpServer`, `setMcpServers`) | yes |
| Keep, resume and name sessions | yes: a session bears its mind's name |
| Go on after a crash | the unanswered line is handed over again; planned: Claude Code's own continuation |
| Compact at a chosen size | yes, Claude Code itself (`autoCompactWindow`): a mind at 200,000 tokens, the `worker` at 120,000. Before the next request, so in the middle of a turn too, and whoever waits for that turn waits for it; background and idle compaction are for sessions with a screen |
| Say which of the owner's settings are not taken | yes (`readable`): given one it refuses, Claude Code drops them all, `crossSessionInbound` and `autoCompactWindow` included. It says so itself (`settings_not_in_effect`), but only once a session has got a message; a number under its least, or a key only managed settings may hold, it passes over without a word (seen, 2.1.358) |
| Pass the owner's settings on | yes, into a box too: `[claude_code]` through `settings`, the variables for models, requests and limits (`ownerEnv`), and the relay's key as the kind of credential the owner has (a subscription keeps its one-hour cache and its limits' reset times) |
| Show running subagents' progress | what each was started for, in `/gm who` |
| Side questions, rewinding, diffs, previews, attachments, voice, session lists | no: they serve a person at a screen |

## What the owner chooses, and what stays fixed

A choice is opened through Claude Code's own setting or variable where there is one, else in `host.toml`; the value here is
the default. An owner need not set anything: models are Claude Code's defaults, which move on by themselves, and no model id
stands in the host. A number becomes a setting only when an owner has asked for it: each one is something to read.

| The owner's | Default | Through |
|---|---|---|
| Stand-in models | Sonnet, Opus | `[claude_code] fallbackModel` |
| A mind's model where the server names none | Claude Code's | `[claude_code] model` (Claude Code's `ANTHROPIC_MODEL`, where set, wins over it) |
| A mind's effort where the server names none | low | `effort` |
| Model of the `worker` and other subagents (a fork keeps its mind's) | Opus for the `worker` | `CLAUDE_CODE_SUBAGENT_MODEL` with `CLAUDE_CODE_SUBAGENT_MODEL_FORCE=1` |
| The `worker`'s effort and compaction size | medium, 120,000 tokens | its definition in a copy of the plugin (`plugin_dir`). Claude Code's settings reach only every mind and helper at once: `CLAUDE_CODE_AUTO_COMPACT_WINDOW` can only make the size smaller |
| Size at which a mind compacts | 200,000 tokens (Claude Code compacts about 33,000 before it) | `[claude_code] autoCompactWindow`. Claude Code's own would be about 967,000 in a box: its smaller one for models of a million comes by a feature flag, which a box does not fetch (seen, 2.1.358). In three recorded games that would have doubled the cost; 200,000 cost what compacting at 120,000 between turns did, with a quarter fewer compactions (calculated from their token counts) |
| Turns, output, retries, subagents at once, web searches | Claude Code's | `CLAUDE_CODE_MAX_…` |
| Time limits of shell commands | Claude Code's | `BASH_DEFAULT_TIMEOUT_MS`, `BASH_MAX_TIMEOUT_MS` |
| Task list | off on newer models | `CLAUDE_CODE_ENABLE_TODO_TOOLS` |
| How long a closed mind's transcripts stay | 30 days | `[claude_code] cleanupPeriodDays` |
| Processes, spend, pause after a limit, a poll's wait, a box's memory and disk | [host settings](../../docs/reference/gm-host.md) | `host.toml` |

| Fixed | Value | Why |
|---|---|---|
| A call to the bridge; a protocol call; a poll | 120 s; 70 s; its wait and 15 s | Protocol: the bridge's own waits end within 50 s |
| How long Claude Code may take to stop | 5 s, then the process is ended | `/gm stop` has to work at once, whatever the engine does |
| How long a rest lasts before it is told | 0.5 s | Measured: a finished task wakes the next turn a few ms later |
| A retry that counts as a limit | 30 s | A shorter one is a moment's crowding, which Claude Code waits out by itself |
| Tries again: reports, protocol calls, a failed process | 2 s; four times; 1 s doubling to 5 min, told at the third | Internal: nothing is lost in between |
| A limit's end told again; deliveries and subagents remembered; destinations between reports | when it moves by 1 min; 5,000 and 500; 64 | Internal bounds, far over what a server reaches |
| How often a box's memory, disk and destinations are read | 5 s, 60 s, 60 s | The caps are the owner's; reading more often costs the server |
| A full folder's box stopped again | after a tenth of `disk_mb` | It follows the owner's number |
| The budget's window | an hour | It is the setting's meaning (`budget_usd_per_hour`) |
| Token weights of a boxed mind's spend | the provider's price ratios and its fee for a web search | A fact, not a choice; the rates come from Claude Code's results (`modelPricing` changes them from managed settings only; seen, 2.1.358) |
| A box's priority, its closed addresses, the relay's paths | the lowest; private and local ones; the model's and the bridge's | The server wins the CPU; the rest is the box's boundary |

## The weekly look

1. `cd mcp/gm/host && npm ci && npm run parity` reads the newest published SDK and lists each option, method, message,
   field, hook, tool and function without a verdict in `parity.toml`, each verdict whose name is gone, the tools a mind
   goes without, with their reasons, and the settings that came since the version above: an owner's pass through to a mind
   (`[claude_code]`), so one that opens something goes into `HOST_KEYS`. It only reports: no build or update waits for it. Then see what changed in the names already judged, and in what the types do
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
