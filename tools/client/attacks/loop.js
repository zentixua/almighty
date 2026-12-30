// Ends: computed for over 2000 ms
// An endless loop in a handler: the game must not wait for it.
setTimeout(() => { for (;;); }, 200);
