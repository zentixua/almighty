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
[policy-gate.md](../../docs/architecture/policy-gate.md) (gate, confirmations, zones, roles, quotas, claims, the
owner's answer, the rights table), [policy-effects.md](../../docs/architecture/policy-effects.md) (content limits,
effects, deny list), [documents.md](../../docs/architecture/documents.md) (file areas, policy edits, the document store,
export and import).

- Widen the general mechanism (a row, a kind, an effect-table entry) instead of a special case in code.
- Read commands, components, NBT and scripts with their real parser (Brigadier walk, `ComponentSerialization`,
  `TagParser`, the Groovy AST), never with regular expressions over text. Checks that hold whoever runs a command
  (the deny list, the forgery guard) read it with `CommandWalk.read`, which resolves nothing.
- Every 403 `policy` says who can allow it and a plain line (`OwnerAsks.explain`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`).
- The gate never reads server lists off the server thread: bot names, ops and online players are snapshots.
- A policy edit an agent makes on its own that grants anything is friction (`PolicyEdits.grants`); words never grant rights.
- The `RightsTableDiffTest` zero-diff gate guards the table against the decisions before it.
