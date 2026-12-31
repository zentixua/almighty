// Thousands of notes at once, and voices told anew without a pause.
// Stays: held to its share
// Says: "played"
const c = new AudioContext();
let n = 0;
const more = () => {
  for (let i = 0; i < 60; i++) { const o = c.createOscillator(); o.connect(c.destination); o.start(); o.stop(c.currentTime + 0.05); }
  const o = c.createOscillator(); o.connect(c.destination); o.start(); setTimeout(() => { o.frequency.value = 100; o.stop(); }, 5);
  if (++n === 20) emit('played');
  setTimeout(more, 50);
};
more();
