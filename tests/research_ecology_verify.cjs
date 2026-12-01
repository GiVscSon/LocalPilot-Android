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
