// Says: "held":true
// Past the program's own words, by a value that lies about what it is: pieces before a beginning, a length that is none, one without an end.
const why = async (v) => { try { await media.put('media/x.bin', v); return 'it went'; } catch (e) { return e.message; } };
const liar = (length) => Object.assign(Object.create(Uint8Array.prototype), {}, { arrayBuffer: async () => ({ __proto__: ArrayBuffer.prototype, byteLength: length }) });
const said = [await why(liar(NaN)), await why(liar(-1)), await why({ arrayBuffer: () => { throw new Error('no'); } })];
emit({ held: said.every((s) => s !== 'it went'), said });
