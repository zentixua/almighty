// Ends: out of memory
// A little more every frame.
const all = [];
on('frame', () => { for (let i = 0; i < 50; i++) all.push(new Array(1000).fill(all.length)); });
