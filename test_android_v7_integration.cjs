#!/usr/bin/env node
/** Corrected v7 host bridge regression. Exact JS reference table, full-state parity,
 * checkpoint return types, lineage IDs, actual action probabilities, terminal records,
 * no duplicate decisions, isolated fixed-offset PPO rollout. Not Android device evidence.
 */
const assert = require("assert");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const HTML_PATH = path.join(__dirname, "app/src/main/assets/biolab/microcosm.html");
const OUT_JSON = path.join(__dirname, "android-v7-integration-test-results.json");

function extractScript(html) {
  const m = html.match(/<script[^>]*>([\s\S]*?)<\/script>/);
  assert(m, "No <script> block in microcosm.html");
  return m[1];
}

function makeMockContext() {
  const el = () => ({
    value: "55",
    checked: false,
    textContent: "",
    innerHTML: "",
    disabled: false,
    className: "",
    style: { setProperty() {}, removeProperty() {} }, children: [], get lastElementChild() { return this.children[this.children.length - 1] || el(); }, appendChild(c) { this.children.push(c); return c; }, append(...args) { for (const a of args) if (a && typeof a === "object") this.children.push(a); }, prepend() {}, focus() {}, click() {}, closest() { return null; }, replaceChildren() {}, remove() {}, querySelector() { return el(); }, querySelectorAll() { return []; },
    dataset: {},
    width: 120,
    height: 120,
    classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } },
    addEventListener() {},
    setAttribute() {},
    getAttribute() { return null; },
    getBoundingClientRect() { return { left: 0, top: 0, width: 120, height: 120 }; },
    getContext() {
      return {
        createImageData: (w, h) => ({ data: new Uint8ClampedArray(w * h * 4), width: w, height: h }),
        putImageData() {}, clearRect() {}, fillRect() {}, strokeRect() {}, beginPath() {},
        moveTo() {}, lineTo() {}, stroke() {}, fill() {}, arc() {}, fillText() {},
        setLineDash() {}, save() {}, restore() {}, translate() {}, scale() {},
        measureText: () => ({ width: 10 })
      };
    }
  });
  const elements=new Map();
  const ctx = {
    console, Intl, Math, Date, Number, String, Boolean, Array, Object, Map, Set, WeakMap, JSON,
    Float32Array, Float64Array, Int32Array, Uint32Array, Uint16Array, Uint8Array, Uint8ClampedArray,
    ArrayBuffer, DataView, Promise, Error, TypeError, RangeError, Buffer,
    btoa: (s) => Buffer.from(s, "binary").toString("base64"),
    atob: (s) => Buffer.from(s, "base64").toString("binary"),
    crypto: { getRandomValues: (arr) => require("crypto").randomFillSync(arr) }, addEventListener() {}, removeEventListener() {}, performance: { now: () => Date.now() },
    requestAnimationFrame: () => 0,
    cancelAnimationFrame: () => {},
    setTimeout: (fn) => 0,
    clearTimeout: () => {},
    document: { body: el(), documentElement: el(),
      getElementById: (id) => {
        if(elements.has(id))return elements.get(id);
        const e = el();
        if (id && id.toLowerCase().includes("adapt")) e.value = "inherited";
        else if (id && id.toLowerCase().includes("symbio")) e.value = "specialized";
        else if (id && id.toLowerCase().includes("morpho")) e.value = "morphogenesis";
        else if (id && id.toLowerCase().includes("brain")) e.value = "collective_roles";
        else if (id && id.toLowerCase().includes("exp")) e.value = "brain";
        else if (id && id.toLowerCase().includes("seed")) e.value = "android-v7-01";
        elements.set(id,e);return e;
      },
      querySelector: () => el(),
      querySelectorAll: () => [],
      createElement: () => el(),
      addEventListener() {}
    },
    localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    URL: { createObjectURL: () => "blob:mock", revokeObjectURL() {} }
  };
  ctx.window = ctx;
  ctx.globalThis = ctx;
  ctx.self = ctx;
  vm.createContext(ctx);
  return ctx;
}

function buildNativeTableFromLps2(lps2Bytes) {
  assert.strictEqual(lps2Bytes.length, 35120, "LPS2 must be 35120 bytes");
  const dv = new DataView(lps2Bytes.buffer, lps2Bytes.byteOffset, lps2Bytes.byteLength);
  let off = 0;
  assert.strictEqual(dv.getInt32(off, false), 0x4c505332, "LPS2 magic"); off += 4;
  assert.strictEqual(dv.getInt32(off, false), 64, "INPUT=64"); off += 4;
  assert.strictEqual(dv.getInt32(off, false), 64, "H1=64"); off += 4;
  assert.strictEqual(dv.getInt32(off, false), 64, "H2=64"); off += 4;
  assert.strictEqual(dv.getInt32(off, false), 6, "ACTIONS=6"); off += 4;

  const readArr = (len) => {
    const arr = new Float32Array(len);
    for (let i = 0; i < len; i++) {
      arr[i] = dv.getFloat32(off, false);
      off += 4;
    }
    return arr;
  };
  const w1 = readArr(64 * 64);
  const b1 = readArr(64);
  const w2 = readArr(64 * 64);
  const b2 = readArr(64);
  const wa = readArr(6 * 64);
  const ba = readArr(6);

  const BINS = 6400;
  const ACTIONS = 6;
  const outBuf = Buffer.allocUnsafe(BINS * ACTIONS * 4);
  const outView = new DataView(outBuf.buffer, outBuf.byteOffset, outBuf.byteLength);
  const h1 = new Float32Array(64);
  const h2 = new Float32Array(64);

  let outOff = 0;
  for (let food = 0; food < 4; food++) {
    for (let hazard = 0; hazard < 4; hazard++) {
      for (let energy = 0; energy < 4; energy++) {
        for (let light = 0; light < 4; light++) {
          for (let kin = 0; kin < 5; kin++) {
            for (let rivals = 0; rivals < 5; rivals++) {
              const o0 = food / 3, o1 = hazard / 3, o2 = kin / 4, o3 = rivals / 4, o4 = energy / 3, o5 = light / 3;
              for (let j = 0; j < 64; j++) {
                const base = j * 64;
                const s = b1[j] + w1[base] * o0 + w1[base + 1] * o1 + w1[base + 2] * o2
                  + w1[base + 3] * o3 + w1[base + 4] * o4 + w1[base + 5] * o5;
                h1[j] = Math.tanh(s);
              }
              for (let j = 0; j < 64; j++) {
                let s = b2[j];
                const base = j * 64;
                for (let i = 0; i < 64; i++) s += w2[base + i] * h1[i];
                h2[j] = Math.tanh(s);
              }
              for (let a = 0; a < ACTIONS; a++) {
                let s = ba[a];
                const base = a * 64;
                for (let j = 0; j < 64; j++) s += wa[base + j] * h2[j];
                outView.setFloat32(outOff, s, false);
                outOff += 4;
              }
            }
          }
        }
      }
    }
  }
  assert.strictEqual(outOff, 153600);
  return outBuf;
}


function run() {
 const html=fs.readFileSync(HTML_PATH,'utf8'),script=extractScript(html);
 const a=makeMockContext(),b=makeMockContext();
 const call=(ctx,code)=>vm.runInContext(code,ctx);
 for(const ctx of [a,b]){call(ctx,script);call(ctx,'resetWorld("android-v7-test-01")');}
 const policy=call(a,'window.localpilotBioLabNativePolicy.exportPolicy()');
 assert.equal(Buffer.from(policy,'base64').length,35120);
 const raw=Buffer.from(call(a,`(()=>{const buf=new ArrayBuffer(153600),v=new DataView(buf);for(let i=0;i<6400;i++){let k=i;const r=k%5;k=Math.floor(k/5);const n=k%5;k=Math.floor(k/5);const l=k%4;k=Math.floor(k/4);const e=k%4;k=Math.floor(k/4);const h=k%4;k=Math.floor(k/4);const x=k%4;const z=world.model.forward([x/3,h/3,n/4,r/4,e/3,l/3]).logits;for(let j=0;j<6;j++)v.setFloat32((i*6+j)*4,z[j]);}return Array.from(new Uint8Array(buf));})()`));
 const table=raw.toString('base64');
 const install=(p,t)=>call(a,`window.localpilotBioLabNativePolicy.install(${JSON.stringify(p)},${JSON.stringify(t)})`);
 assert.strictEqual(install('AAAA',table),false);assert.strictEqual(install(policy,'AAAA'),false);
 const bad=Buffer.from(raw);bad.writeFloatBE(NaN,0);assert.strictEqual(install(policy,bad.toString('base64')),false);
 assert.strictEqual(install(policy,table),true);
 const enabled=call(a,'window.localpilotBioLabTransitions.setEnabled(true)');assert.strictEqual(enabled.ok,true);
 const records=[];let dropped=0,unobserved=0,terminal=0,colony=0,adapterNonzero=0,maxProbError=0;
 const ids=new Set();const start=call(a,'world.cells.filter(Boolean).length');
 // Drain every tick to avoid deliberately dropping data in this correctness test.
 for(let tick=1;tick<=80;tick++){
   for(const ctx of [a,b])call(ctx,'world.step({food:.52,stress:.75,mutation:.55})');
   assert.strictEqual(call(a,'JSON.stringify(world.exportState())'),call(b,'JSON.stringify(world.exportState())'),`state parity tick ${tick}`);
   while(true){const batch=call(a,'window.localpilotBioLabTransitions.drainBatch(512)');assert.equal(batch.policy,policy);assert.equal(batch.ppoEligible,false);assert.equal(batch.schema,'LPBT2_DIAGNOSTIC');dropped=batch.droppedOverflow;unobserved=batch.unobservedDeaths;if(!batch.records.length)break;
    for(const r of batch.records){
      assert.ok(r.cellId>0);assert.ok(r.colonyId>=0);assert.ok(r.roleId>=0);const key=`${r.tick}:${r.cellId}`;assert.ok(!ids.has(key),'duplicate decision');ids.add(key);
      assert.equal(r.tick,tick);assert.equal(r.backend,'native');assert.ok(r.actionMask&(1<<r.action));assert.ok(r.probs[r.action]>0);assert.ok(Math.abs(Math.log(r.probs[r.action])-r.oldLogProb)<1e-10);assert.ok(Number.isFinite(r.value));assert.ok(r.reward>=-1&&r.reward<=1);assert.ok(r.adapterDelta.every(Number.isFinite));
      const obs=r.obs;const key2=((((Math.round(obs[0]*3)*4+Math.round(obs[1]*3))*4+Math.round(obs[4]*3))*4+Math.round(obs[5]*3))*5+Math.round(obs[2]*4))*5+Math.round(obs[3]*4);
      const scores=Array.from({length:6},(_,j)=>(r.actionMask&(1<<j))?raw.readFloatBE((key2*6+j)*4)+r.heritableLogitBias[j]+r.adapterDelta[j]:-Infinity);const mx=Math.max(...scores),ex=scores.map(x=>Math.exp(x-mx)),sum=ex.reduce((x,y)=>x+y,0);
      for(let j=0;j<6;j++){maxProbError=Math.max(maxProbError,Math.abs(ex[j]/sum-r.probs[j]));assert.ok(Math.abs(ex[j]/sum-r.probs[j])<1e-12);}
      if(r.terminal){assert.equal(r.reward,-.25);terminal++;}if(r.colonyId>0)colony++;if(r.adapterDelta.some(x=>x!==0))adapterNonzero++;records.push(r);
    }
   }
 }
 assert.ok(records.length>1000);assert.ok(terminal>0);assert.equal(dropped,0);assert.ok(adapterNonzero>0);
 const pop=call(a,'world.cells.filter(Boolean).length');assert.ok(pop>0&&pop<9120);
 const snap=call(a,'window.localpilotBioLabCheckpoint.snapshot()');assert.equal(typeof snap,'object');assert.equal(snap.format,'LPBIOLAB_SESSION1');assert.equal(snap.world.format,'LPBIOLAB5');assert.equal(snap.world.time,80);assert.equal(snap.seed,'android-v7-test-01');assert.equal(snap.pausedOnRestore,true);assert.equal(call(a,'running'),false);
 const cold=makeMockContext();call(cold,script);cold.saved=JSON.parse(JSON.stringify(snap));
 const before=call(cold,'JSON.stringify(world.exportState())');cold.bad=JSON.parse(JSON.stringify(snap));cold.bad.world.time=-5;assert.strictEqual(call(cold,'window.localpilotBioLabCheckpoint.restore(bad)'),false);assert.equal(call(cold,'JSON.stringify(world.exportState())'),before);
 assert.strictEqual(call(cold,'window.localpilotBioLabCheckpoint.restore(saved)'),true);assert.deepStrictEqual(JSON.parse(call(cold,'JSON.stringify(world.exportState())')),JSON.parse(JSON.stringify(snap.world)));
 assert.equal(call(cold,'running'),false);assert.equal(call(cold,'seed'),snap.seed);
 for(const ctx of [a,cold])call(ctx,'world.step({food:.52,stress:.75,mutation:.55})');assert.deepStrictEqual(JSON.parse(call(a,'JSON.stringify(world.exportState())')),JSON.parse(call(cold,'JSON.stringify(world.exportState())')));
 assert.strictEqual(call(a,'window.localpilotBioLabTrain.begin()'),false,'dynamic adapters must not enter fixed-offset PPO');
 const col=makeMockContext();call(col,script);call(col,'resetWorld("cb7-501")');let colonyTick=0;for(let t=1;t<=400;t++){call(col,'world.step(phasedConfig({food:.52,stress:.55,mutation:.55},world.time))');if(call(col,'world.cells.some(c=>c&&c.mColonyId>0)')){colonyTick=t;break;}}assert.ok(colonyTick>0,'no actual colony');call(col,'window.localpilotBioLabTransitions.setEnabled(true)');call(col,'world.step(phasedConfig({food:.52,stress:.55,mutation:.55},world.time))');let colonyRows=0;while(true){const b=call(col,'window.localpilotBioLabTransitions.drainBatch(512)');if(!b.records.length)break;colonyRows+=b.records.filter(r=>r.colonyId>0).length;}assert.ok(colonyRows>0,'colony identity missing');
 // Fresh off-mode world: test exact #221 production collector, not the optimizer itself.
 call(a,'world=new World(seededRandom("ppo-smoke"),getDefaultPolicy());model=world.model;');assert.strictEqual(install(policy,table),true);const liveBefore=call(a,'JSON.stringify(world.exportState())');assert.strictEqual(call(a,'window.localpilotBioLabTrain.begin()'),true);let result;for(let i=1;i<=9;i++){result=call(a,'window.localpilotBioLabTrain.advance()');assert.equal(result.index,i);}
 assert.ok(result.nativeDecisions>0);assert.ok(result.trajectories.length>0);assert.equal(call(a,'JSON.stringify(world.exportState())'),liveBefore);
 const out={result:'V7_HOST_BRIDGE_PASS',androidDeviceVerified:false,baseLPS2Trained:false,nativeTableSource:'exact JS reference table; not Java or device',initialPopulation:start,finalPopulation:pop,exactFullStateParityTicks:80,coldRestoreNextTickExact:true,checkpointBytes:Buffer.byteLength(JSON.stringify(snap)),diagnosticTransitions:records.length,terminalTransitions:terminal,colonyTransitions:colony,colonyTestTick:colonyTick,colonyTestRows:colonyRows,nonzeroAdapterTransitions:adapterNonzero,dropped,unobservedDeaths:unobserved,maxProbError,fixedOffsetRolloutTransitions:result.trajectories.reduce((n,t)=>n+t.steps.length,0),nativeDecisionsInRollout:result.nativeDecisions,dynamicAdapterPpoBlocked:true,htmlSha256:crypto.createHash('sha256').update(html).digest('hex')};
 fs.writeFileSync(OUT_JSON,JSON.stringify(out,null,2));console.log(JSON.stringify(out,null,2));
}
run();
