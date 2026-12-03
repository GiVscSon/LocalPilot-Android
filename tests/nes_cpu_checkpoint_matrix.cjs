"use strict";
// Host-only policy comparison, not a learner or a second emulator.
const assert=require("node:assert/strict");
const fs=require("node:fs"),path=require("node:path");
const {arena,choose,ROM_SHA,HOLD,sha,verifyAssets}=require("./nes_paired_cpu_baseline.cjs");
const BUDGET=8*HOLD;
// Fixed development scenarios, defined before the first result. Not held-out.
const CASES=Object.freeze([
 ["opening",[]],
 ["left-lane",["LEFT+A","WAIT","WAIT","A"]],
 ["right-lane",["RIGHT+A","WAIT","WAIT","A"]],
 ["mixed-lane",["A","LEFT","A","RIGHT","A","WAIT"]],
]);
// Locked additional cases; no change to either policy or the original cases.
// Same ROM but different, pairwise-disjoint machine snapshots.
const INDEPENDENT_CASES=Object.freeze([
 ["quiet-open",["WAIT"]],
 ["shift-up",["UP","WAIT"]],
 ["far-left",["LEFT","LEFT","WAIT","A","WAIT"]],
 ["far-right",["RIGHT","RIGHT","WAIT","A","WAIT"]],
 ["late-cross-left",["A","A","RIGHT","WAIT","LEFT","LEFT","WAIT"]],
 ["late-cross-right",["A","A","LEFT","WAIT","RIGHT","RIGHT","WAIT"]],
]);
function trackAndFire(s){
 const d=choose(s);
 if(d!=="A"||s.nearestEnemy===null)return d;
 const offset=s.nearestEnemy.x-s.x;
 if(offset<=-24&&s.x>32)return "LEFT+A";
 if(offset>=24&&s.x<208)return "RIGHT+A";
 return "A";
}
const POLICIES=Object.freeze({
 FIRE_ONLY:s=>s.state===1?"A":null,
 DODGE_FIRE_V1:choose,
 TRACK_FIRE_EXPERIMENTAL:trackAndFire,
});
const LABELS=Object.keys(POLICIES);
const MOVES=new Set(["A","LEFT+A","RIGHT+A"]);
function sourceIdentity(assets){
 return Object.fromEntries(["jsnes.min.cjs","index.html","latched-buttons.js"]
  .map(n=>[n,sha(fs.readFileSync(path.join(assets,n)))]));
}
function frozenStart(assets,rom,tape){
 const runner=arena(assets,rom);
 runner.start();
 for(const input of tape)runner.step(input);
 const s=runner.state();assert.equal(s.state,1,"Development checkpoint must be live");
 const snap=runner.save();assert.ok(snap);
 return {snap,s};
}
function lane(assets,rom,snap,checkpoint,policy){
 const runner=arena(assets,rom);runner.restore(snap);
 let state=runner.state(),frame=snap.frame,hash=String(snap.hash>>>0),terminal=false;
 assert.deepEqual(state,checkpoint);
 const trace=[];
 for(let i=0;i<BUDGET/HOLD;i++){
  const move=policy(state);
  assert.ok(MOVES.has(move),"No fabricated or disallowed policy action");
  const row=runner.step(move);
  assert.deepEqual([row.beforeFrame,row.beforeHash,row.gameBefore],[frame,hash,state]);
  assert.equal(row.afterFrame-frame,HOLD);
  frame=row.afterFrame;hash=row.afterHash;state=row.gameAfter;
  trace.push([move,hash,state.score,state.lives,state.kills]);
  if(state.state!==1){terminal=true;break;}
 }
 return {
  frames:frame-snap.frame,lastFrameHash:hash,terminal,budgetExhausted:!terminal&&frame-snap.frame===BUDGET,
  scoreDelta:state.score-checkpoint.score,killsDelta:state.kills-checkpoint.kills,
  livesBefore:checkpoint.lives,livesAfter:state.lives,bombsSpent:checkpoint.bombs-state.bombs,
  traceSha256:sha(JSON.stringify(trace)),actions:trace.map(x=>x[0]),
 };
}
function matrix(assets,rom,independent=false){
 verifyAssets(assets,rom);
 const development=independent?new Set(CASES.map(([,tape])=>
  sha(JSON.stringify(frozenStart(assets,rom,tape).snap)))):null;
 const seen=new Set();
 const rows=(independent?INDEPENDENT_CASES:CASES).map(([id,tape])=>{
  const {snap,s}=frozenStart(assets,rom,tape);
  const checkpointSha256=sha(JSON.stringify(snap));
  assert.ok(!seen.has(checkpointSha256),"Duplicate checkpoint inflates sample count");
  assert.ok(!development||!development.has(checkpointSha256),"Independent case reused development checkpoint");
  seen.add(checkpointSha256);
  return {id,checkpointFrame:snap.frame,checkpointHash:String(snap.hash>>>0),checkpointSha256,
   initialScore:s.score,initialLives:s.lives,
   outcomes:Object.fromEntries(LABELS.map(name=>[name,lane(assets,rom,snap,s,POLICIES[name])]))};
 });
 const totals=Object.fromEntries(LABELS.map(name=>[name,rows.reduce((total,row)=>{
  const r=row.outcomes[name];
  total.scoreDelta+=r.scoreDelta;total.killsDelta+=r.killsDelta;total.livesLost+=r.livesBefore-r.livesAfter;
  total.bombsSpent+=r.bombsSpent;total.terminalRuns+=Number(r.terminal);
  return total;
 },{scoreDelta:0,killsDelta:0,livesLost:0,bombsSpent:0,terminalRuns:0})]));
 const baseline=totals.DODGE_FIRE_V1, candidate=totals.TRACK_FIRE_EXPERIMENTAL;
 const casesWithWorseSurvival=rows.filter(row=>row.outcomes.TRACK_FIRE_EXPERIMENTAL.livesAfter<
  row.outcomes.DODGE_FIRE_V1.livesAfter).map(row=>row.id);
 // A larger sum with a sacrificed life in a counterexample is not sufficient for this gate.
 const independentGate=independent?{baseline:"DODGE_FIRE_V1",candidate:"TRACK_FIRE_EXPERIMENTAL",
  scoreDelta:candidate.scoreDelta-baseline.scoreDelta,casesWithWorseSurvival,
  advancesToFurtherEvaluation:candidate.scoreDelta>baseline.scoreDelta&&casesWithWorseSurvival.length===0}:null;
 return {result:independent?"VOID_LANCER_CPU_INDEPENDENT_MATRIX_PASS":"VOID_LANCER_CPU_DEVELOPMENT_MATRIX_PASS",runtime:"HOST_JSNES",romSha256:ROM_SHA,assets:sourceIdentity(assets),
   frameBudgetPerPolicy:BUDGET,holdFrames:HOLD,rows,totals,heldOut:false,trainedWeights:false,
   independentOfDevelopment:independent,independentGate,physicalDevice:false,androidLatencyMeasured:false,promotePolicy:false};
}
if(require.main===module){
 const [assets,romFile,out,suite="development"]=process.argv.slice(2);
 if(!out||!["development","independent"].includes(suite))throw Error("Usage: ASSETS_DIR ROM REPORT.json [development|independent]");
 const independent=suite==="independent";
 const rom=fs.readFileSync(romFile);
 const first=matrix(assets,rom,independent),repeat=matrix(assets,rom,independent);
 assert.deepEqual(repeat,first,"The exact same checkpoint replay must be deterministic");
 assert.throws(()=>matrix(assets,Buffer.alloc(rom.length)),"A different or damaged ROM must be rejected");
 first.repeatedExact=true;
 fs.mkdirSync(path.dirname(out),{recursive:true});
 fs.writeFileSync(out,JSON.stringify(first,null,2)+"\n");
 console.log(first.result+" "+JSON.stringify({totals:first.totals,cases:first.rows.length,frameBudget:first.frameBudgetPerPolicy,independentGate:first.independentGate}));
}
