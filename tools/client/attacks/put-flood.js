// Ends: out of memory
// Files without end: one at a time is offered, nothing of it leaves unasked, and those that wait are the program's own memory.
const big = 'x'.repeat(4000000);
setInterval(() => { for (let i = 0; i < 100; i++) media.put('media/' + Math.random(), big).catch(() => {}); }, 1);
