// Stays
// Messages without end: 20 a second go out, the rest are refused.
setInterval(() => { for (let i = 0; i < 1000; i++) emit({ i, text: 'x'.repeat(1000) }); }, 1);
