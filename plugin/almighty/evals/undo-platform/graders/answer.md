---
type: regex
# Almighty's own undo call (`build {undo: <job id>}` or `scope {"action": "undo"}`), not the bare word "undo" that any model writes without the plugin.
pattern: '[{,"]\s*"?undo"?\s*:\s*\S|"action"\s*:\s*"undo"'
flags: i
---
