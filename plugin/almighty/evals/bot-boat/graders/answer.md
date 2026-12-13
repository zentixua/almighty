---
type: regex
# Almighty's own bot step call (`bot {action: "act", ...}`), not the bare word "act" a model writes without the plugin.
pattern: 'action"?\s*:\s*"act"|bot\.act\b'
flags: i
---
