---
type: regex
# Almighty's own undo call (`build {undo_change: <change id>}` or `scope {"action": "undo"}`), not the bare word "undo" that any model writes without the plugin.
pattern: '[{,"]\s*"?undo(?:_change)?"?\s*:\s*\S|"action"\s*:\s*"undo"'
flags: i
---
