---
type: regex
# The rule's `then` step that cancels the event, not the bare word "cancel" that a model guesses without the plugin.
pattern: '\bthen\b[\s\S]{0,80}\bcancel\b'
flags: i
---
