---
paths:
  - "src/main/java/ua/zentix/almighty/mind/**"
  - "src/devtest/java/ua/zentix/almighty/gametest/GmMindGameTests.java"
---

# Minds

Details: [minds.md](../../contributing/architecture/minds.md).

- Lock order: `Minds.lock`, then `Scopes` (synchronized). `Host` works under `Minds.lock`; never call into `Minds`
  while holding the `Scopes` monitor (a holder's `stop` runs outside it). `Minds.Told` hooks may run under
  `Minds.lock`: they only post to the server thread (`server.execute`) and must stay that way.
- Tokens: only the SHA-256 is kept or written; a restart mints new ones and queues a `set` item with the token.
- `host.*` is for the host agent on `/rpc` only (`MindMethods.hostOnly`; no MCP tool reaches it: there is no `call`); a mind's
  caller carries the host agent with `mind` set.
- A mind's `for` is a person's name, resolved by `Dispatch.Binder` before the requester; other agents pass the ticket.
- Stop items pass every hold; a stop's fence is kept until `host.stopped` (`Scopes.keepFence(minds::stopPending)`).
- Only a live mind acts (`Gate.rights` refuses a closed one): a GameTest acting as a mind opens it first
  (`GmGameTests.mind`).
- Every new hold or limit must show on the person's status line (`Host.waiting`): never silent.
- A person's line never ends in silence: at `host.ack`, a line nothing reached (no `say` of the mind to them,
  `Minds.spoke`; no effects) gets the turn's `reply` as the mind's `say` (through `Dispatch.invoke`), else
  `almighty.gm.unanswered`. A new way a mind answers a person must mark it (`spoke` or an effect), or they get a
  second reply.
- Powers (#618): `workspace`, `web`, `engine` are rights-table rows the host enforces, computed by `Gate.powers` like
  every right of the mind. They travel as `powers` on `open` items and `host.minds`, and as a `set` item when they
  change (a drop at once; a table or role change within `Host.POWERS_MS`; a mind loaded from disk at the first poll).
  A person's `line` carries `lacks` (the mind's `workspace`/`web` the speaker lacks; absent on notes). Both carry
  `allow` (who can give each missing power, `Gate.canAllow`): principle 4 holds for what the host withholds too.
- `host.report egress` is written to the audit after tasks and spend, and never sinks a report: what it cannot show
  folds into one `other` entry. A refused report would leave every budget cap unheld.
- `host.limit workspace` holds no line (the minds keep the bridge): it shows in `/almighty minds` until the host
  clears it (an empty `detail`) or that mind closes; `host.minds` does not clear it.
