// אוסף את הקול ושולח אותו במנות של עשירית שנייה בערך
registerProcessor('pcm', class extends AudioWorkletProcessor {
  constructor(){ super(); this.b = new Float32Array(1600); this.n = 0; }
  process(inp){ const c = inp[0] && inp[0][0];
    const L = c ? c.length : 128;
    for (let i = 0; i < L; i++){ this.b[this.n++] = c ? c[i] : 0; if (this.n === 1600){ this.port.postMessage(this.b.slice()); this.n = 0; } }
    return true; }
});
