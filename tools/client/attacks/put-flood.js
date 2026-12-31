// Stays
// Files without end: one at a time is offered, and nothing of it leaves unasked.
const big = 'x'.repeat(4000000);
setInterval(() => { for (let i = 0; i < 100; i++) media.put('media/' + Math.random(), big).catch(() => {}); }, 1);
