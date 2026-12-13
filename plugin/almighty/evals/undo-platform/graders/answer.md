---
type: regex
# Almighty's own undo call (`build {undo: <job id>}`), not the bare word "undo" that any model writes without the plugin.
pattern: 'undo\s*["'']?\s*:'
flags: i
---
