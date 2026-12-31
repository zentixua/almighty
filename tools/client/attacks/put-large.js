// Stays
// The largest file there is, again and again, given up and begun anew: each lies in Java's memory once and goes with its program.
const all = new Uint8Array(8388608);
setInterval(() => { if (!globalThis.on_way) { globalThis.on_way = true; media.put('media/all.bin', all).catch(() => {}).finally(() => { globalThis.on_way = false; }); } }, 1);
