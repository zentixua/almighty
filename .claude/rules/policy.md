---
paths:
  - "src/main/java/ua/zentix/almighty/policy/**"
  - "src/main/java/ua/zentix/almighty/documents/**"
  - "src/main/resources/data/*/almighty/**"
  - "src/main/resources/data/almighty/tags/**"
---

# Policy, rights and effects

Who may do what is one rights table (`policy/rights/`), compiled from method defaults, the policy, the world's profile,
grants and agents' rows; commands are read from vanilla's parse into effects and decided by layers. Read the page for
the part you change before changing it:
[policy-gate.md](../../contributing/architecture/policy-gate.md) (gate, confirmations, zones, roles, quotas, claims, the
owner's answer, the rights table), [policy-effects.md](../../contributing/architecture/policy-effects.md) (content limits,
effects, deny list), [documents.md](../../contributing/architecture/documents.md) (file areas, policy edits, the document store,
export and import).

- Widen the general mechanism (a row, a kind, an effect-table entry) instead of a special case in code.
- Read commands, components, NBT and scripts with their real parser (Brigadier walk, `ComponentSerialization`,
  `TagParser`, the Groovy AST), never with regular expressions over text. Checks that hold whoever runs a command
  (the deny list, the forgery guard) read it with `CommandWalk.read`, which resolves nothing.
- Every 403 `policy` says who can allow it and a plain line (`OwnerAsks.explain`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`).
- The gate never reads server lists off the server thread: bot names, ops and online players are snapshots.
- A policy edit an agent makes on its own that grants anything is friction (`PolicyEdits.grants`); words never grant rights.
- The `RightsTableDiffTest` zero-diff gate guards the table against the decisions before it.
- The file tree (`documents/FileTree`, `FileAccess`; [documents.md](../../contributing/architecture/documents.md#the-file-tree)):
  who reads a file comes from `GmServer.who` (the request), never from parameters; an unreadable file answers exactly
  like a missing one (404, no name in `list` or `search`). Whom a name in a file means is `FileAccess.Name` alone: never
  compare a metadata name as text elsewhere. Owner tables stay `ConfigFiles` paths with their own rows: a
  new owner table is a `FileTree.table` prefix, not a world file. Every write of a file goes
  through the store, so the call's change lists it, its text before its metadata, so the store keeps each earlier text
  with the readers it had; whatever gives out an earlier text asks `FileTree.couldRead`.
- Consent grants (`policy/Grants`, `rights/grants/<person>/`; [policy-gate.md](../../contributing/architecture/policy-gate.md#consent-grants)):
  only the person's own act (`FileAccess.Who.own`, a click ticket) or the owner writes, undoes or removes one; a
  new path that changes a grant's file must check `FileAccess.mayWriteGrant` and announce the change (or mark
  `Grants.stale`), or a revoked grant would still allow. Consent only re-reads an effect as its entry's `self` kind;
  never widen it to a kind the reader raised for harm.
