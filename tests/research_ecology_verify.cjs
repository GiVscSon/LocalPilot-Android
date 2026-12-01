const fs=require('fs'),assert=require('node:assert/strict');
const html=fs.readFileSync('app/src/main/assets/biolab/microcosm.html','utf8');
const core=html.split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const api=new Function(core+'\nreturn {World,seededRandom,getDefaultPolicy,BioLabResearchEvaluation,policySource,parsePolicy};')();
const model=api.getDefaultPolicy(),live=new api.World(api.seededRandom('research-live-control'),model);
const before=JSON.stringify(live.exportState());
const independent=api.parsePolicy(api.policySource.get(model));
const run=new api.BioLabResearchEvaluation(model,independent,'12345678-1234-1234-1234-123456789abc',
 {adaptation:'off',symbiogenesis:'off',morphogenesis:'off'});
let result,last=0;
do{
 result=run.advance();
 assert.ok(result.ticks>last&&result.ticks<=last+4);
 last=result.ticks;
}while(!result.done);
assert.equal(last,800);
assert.equal(result.pairs.length,2);
assert.notEqual(result.pairs[0].seed,result.pairs[1].seed);
for(const pair of result.pairs){
 assert.deepEqual(pair.baseline,pair.candidate,'identical-policy control');
 assert.ok(pair.baseline.popTicks>0&&pair.baseline.stressPopTicks>0);
}
assert.equal(result.autoActivate,false);
assert.equal(JSON.stringify(live.exportState()),before);
assert.throws(()=>run.advance());
console.log(JSON.stringify({result:'RESEARCH_ECOLOGY_HOST_PASS',control:'identical policies',worldTicks:1600,...result}));

const ext=new api.BioLabResearchEvaluation(model,independent,'12345678-1234-1234-1234-123456789abc',
 {adaptation:'off',symbiogenesis:'off',morphogenesis:'off'},'heldout');
const seen=new Set(result.pairs.map(p=>p.seed));let held,prior=0;
do{held=ext.advance();assert.ok(held.ticks>prior&&held.ticks<=prior+4);prior=held.ticks;}while(!held.done);
assert.equal(held.evaluationStage,'heldout');assert.equal(held.seedCount,8);assert.equal(prior,3200);
for(const p of held.pairs){assert(!seen.has(p.seed));seen.add(p.seed);assert.deepEqual(p.baseline,p.candidate);}
assert.equal(seen.size,10);assert.equal(JSON.stringify(live.exportState()),before);assert.equal(held.autoActivate,false);
console.log(JSON.stringify({result:'RESEARCH_HELDOUT_CONTROL_PASS',worldTicks:6400,...held}));
