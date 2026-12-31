# The game master's tools as one set

Decided on 31.12.2026 (#1014), from two designs made apart (#1003, #1007) and a critique of both (#1017). It applies
principle 1 of the [vision](../vision.md#principles) to the tools: what a new need is measured against before a tool, an
argument or an action is added.

## The shared parts

A need is met by widening one of these, so that every tool gains at once.

| Part | What it is | Where |
|---|---|---|
| Condition | One language to choose by any field: equal, more, less, in, contains, exists, `all`, `any`, `not` | `query/` |
| Program | A list of steps: do something, `if`, `repeat … until`, `wait`. A rule's steps call tools, a bot's press keys | `flow/` |
| Record | Before and after of what a change touched, as values by key; undo compares and puts back | `audit/` |
| Row of rights | Who, what, over whom, where, how much, until when | `policy/rights/` |
| File | Whatever must last, changed whole or by one field | `documents/` |

## Decisions

- **No tool for one kind of thing.** A mod's vehicles are rows in the list of entities, not a call of their own.
- **A program is not a script.** Its calls pass the gate as its maker's, in a rule what would need somebody's yes is refused, and it ends
  with its scope. So it needs no right to code. A script stays what reaches game objects, and is the owner's.
- **What undo can restore and whether the owner is asked are two questions.** Better undo of what is done to another player
  does not by itself end the asking.
- **What an answer leaves out for lack of rights is never read as "there is none".**
- **The forms of rights stay five** (a role, a lift, a consent, a zone, a mind's `drop`): they differ in who may write them and
  where they live. The table decides over all of them.

## Turned down

| Proposal | Why |
|---|---|
| Fewer tools by folding (`job` and `area` into `scope`, `view history` into `events`) | Most pairs of action and target mean nothing, the schema cannot say which, and no error found in play is cured |
| A tool of its own for undo | More text than the arguments it replaces; the journal behind them is one already |
| Waiting inside a read (`until` in `entities`) | A program waits; a rule wakes a mind |
| Searching every chest at once | A right of its own has to be decided first |
| Replacing `/almighty export` by copying the folder | A copied folder carries the keys, an export never does |
