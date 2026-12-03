"use strict";
// Host replay only: exact APK JSNES assets, no Android input, model, or release claim.
const fs=require("node:fs"),path=require("node:path"),vm=require("node:vm");
const assert=require("node:assert/strict"),crypto=require("node:crypto");
const {performance}=require("node:perf_hooks");
const sha=data=>crypto.createHash("sha256").update(data).digest("hex");
const HOLD=16, ROM_SHA="5eb801aca68131a3d17fa82d8901d46f6098b878d1e00cd1c47d00c001c2405a";
function gameState(wire){
 const a=wire.split(",").map(Number);
 assert.equal(a.length,14);
 const names=["state","x","y","lives","bombs","stage","score","kills","shots","bullets"];
 return {...Object.fromEntries(names.map((n,i)=>[n,a[i]])),
  nearestEnemy:a[10]<0?null:{x:a[10],y:a[11]},nearestHostileBullet:a[12]<0?null:{x:a[12],y:a[13]}};
}
function choose(s){
 if(s.state!==1)return null;
 // Fixed CPU heuristic, not learned weights: fire, and dodge nearby bullets
 // without consuming bombs. Match the vision agent's 16-frame action budget.
 const b=s.nearestHostileBullet;
 if(b&&b.y>=s.y-26&&b.y<=s.y+9&&Math.abs(b.x-s.x)<=20){
  if((b.x>=s.x&&s.x>32)||s.x>=208)return "LEFT+A";
  if(s.x<208)return "RIGHT+A";
 }
 return "A";
}
function arena(assets,rom){
 const jsnes=require(path.resolve(assets,"jsnes.min.cjs"));
 const {FrameHeldButtons}=require(path.resolve(assets,"latched-buttons.js"));
 const html=fs.readFileSync(path.join(assets,"index.html"),"utf8");
 let epoch="1",lease=null,timer=0,nonce=0;const timers=new Map(),events=[];
 const c={jsnes,FrameHeldButtons,Uint8ClampedArray,Float32Array,
  atob:s=>Buffer.from(s,"base64").toString("latin1"),
  setInterval(fn){timers.set(++timer,fn);return timer;},clearInterval:id=>timers.delete(id),
  addEventListener(){},document:{addEventListener(){},getElementById:id=>id==="screen"?{
   getContext:()=>({createImageData:()=>({data:new Uint8ClampedArray(256*240*4)}),putImageData(){}})
  }:{textContent:""}},GameLabBridge:{onStatus(){},onFrame(){},onStepReady(){},onStepAction(){},
   allowVisionProfile:s=>s===epoch,realGameProfile:s=>s===epoch?"VOID_LANCER_V1":"",
   allowStep:(s,n,f)=>s===epoch&&n===lease&&f===HOLD,
   onRealGameTransition(before,after,start,end){events.push({gameBefore:gameState(before),gameAfter:gameState(after),start,end});}}};
 c.window=c;vm.runInContext(html.match(/<script>\s*([\s\S]*?)<\/script>/)[1],vm.createContext(c),{timeout:3000});
 assert.equal(c.retroLoadRom(rom.toString("base64"),false,false,epoch),true);
 function step(button){
  const before=c.retroSaveState();assert.ok(before,"quiescent before actual input");
  const count=events.length;
  lease=String(++nonce).padStart(22,"c");
  assert.equal(c.retroAiStep(button,HOLD,lease),true);lease=null;
  assert.equal(events.length,count+1);
  const event=events.at(-1),after=c.retroSaveState();assert.ok(after);
  assert.deepEqual([event.start,event.end],[before.frame,after.frame]);
  assert.equal(after.frame-before.frame,HOLD);
  return {button,beforeFrame:before.frame,beforeHash:String(before.hash>>>0),
   afterFrame:after.frame,afterHash:String(after.hash>>>0),gameBefore:event.gameBefore,gameAfter:event.gameAfter};
 }
 return {step,state:()=>gameState(c.readActualGameState()),save:()=>c.retroSaveState(),
  start(){for(let i=0;i<60;i++)for(const fn of [...timers.values()])fn();
   assert.equal(c.retroEnterVisionStepMode(),true);step("START");return c.retroSaveState();},
  restore(snapshot){
   const r=c.retroRestoreState(snapshot,epoch,"2");assert.ok(r,"restore exact real checkpoint");
   epoch="2";assert.deepEqual([r.frame,r.hash],[snapshot.frame,snapshot.hash]);
   assert.equal(c.retroEnterVisionStepMode(),true);assert.equal(c.readActualGameState().split(",")[0],"1");
  }};
}
function verifyAssets(assets,rom){
 assert.equal(sha(rom),ROM_SHA);
 assert.equal(sha(fs.readFileSync(path.join(assets,"jsnes.min.cjs"))),"84946f0dae4bcf3b2dfebe84ad3bfeb1dbcb413bd9b1a69e1f45910a95fd7b41");
}
function paired(assets,rom,snapshot,vision){
 verifyAssets(assets,rom);
 const first=vision[0];assert.ok(vision.length>=4&&vision.length<=16);
 assert.deepEqual([snapshot.frame,String(snapshot.hash>>>0)],[first.beforeFrame,first.beforeHash]);
 const cal=arena(assets,rom);cal.restore(snapshot);
 for(const row of vision){
  const actual=cal.step(row.button);
  for(const key of Object.keys(actual))assert.deepEqual(actual[key],row[key],"Android LFM trace not reproducible for "+key);
 }
 const cpu=arena(assets,rom);cpu.restore(snapshot);
 const rows=[];
 for(let i=0;i<vision.length;i++){
  const state=cpu.state(),start=performance.now(),button=choose(state);
  const policyDecisionMs=performance.now()-start;
  if(button===null)break;
  rows.push({...cpu.step(button),policyDecisionMs});
 }
 assert.ok(rows.length&&rows[0].beforeHash===first.beforeHash);
 return {result:"MATCHED_ROM_CPU_BASELINE_PASS",emulatorTier:"HOST_JSNES_REPLAY",
  androidCpuLatencyMeasured:false,physicalDevice:false,policy:"CPU_DODGE_AND_FIRE_V1_RULE_BASED",romSha256:ROM_SHA,
  checkpointFrame:snapshot.frame,checkpointHash:first.beforeHash,exactVisionReplayVerified:true,
  equalFrameBudget:vision.length*HOLD,cpuFrames:rows.length*HOLD,cpuScoreBefore:first.gameBefore.score,
  cpuScoreAfter:rows.at(-1).gameAfter.score,cpuLivesAfter:rows.at(-1).gameAfter.lives,
  visionScoreAfter:vision.at(-1).gameAfter.score,visionLivesAfter:vision.at(-1).gameAfter.lives,cpu:rows};
}
if(require.main===module){
 const [assets,file,snapshotFile,reportFile]=process.argv.slice(2);
 const rom=fs.readFileSync(file);
 let snapshot,vision;
 if(snapshotFile==="--self-test"){
  const host=arena(assets,rom);snapshot=host.start();
  // Local smoke only uses the same canonical chord, NOT a model result.
  vision=Array.from({length:4},()=>host.step("A+B"));
 }else{
  snapshot=JSON.parse(fs.readFileSync(snapshotFile,"utf8"));
  const report=JSON.parse(fs.readFileSync(reportFile,"utf8"));
  assert.equal(report.result,"REAL_ROM_GGUF_GAME_PROGRESS_PASS");
  assert.equal(report.visionInferencePerformed,true);assert.equal(report.romSha256,ROM_SHA);
  vision=report.transitions;
 }
 const result=paired(assets,rom,snapshot,vision);
 if(snapshotFile==="--self-test"){
  const wrong=structuredClone(vision);wrong[1].afterHash="1";
  assert.throws(()=>paired(assets,rom,snapshot,wrong));
  console.log("PAIRED_CPU_REPLAY_SELF_TEST_PASS "+JSON.stringify(result.cpu.map(x=>[x.button,x.gameAfter.score])));
 }else console.log(JSON.stringify(result));
}

module.exports={arena,choose,ROM_SHA,HOLD,sha,verifyAssets};
