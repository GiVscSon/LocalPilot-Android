// Evaluate a genuinely trained LPS2 candidate on preregistered, disjoint
// diagnostic + held-out worlds. This is a scientific experiment, not release acceptance.
const fs=require('fs'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const html=fs.readFileSync(process.argv[2],'utf8');
const core=html.split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const api=new Function(core+'\nreturn {parsePolicy,BioLabResearchEvaluation};')();
const baseBytes=fs.readFileSync(process.argv[3]),candidateBytes=fs.readFileSync(process.argv[4]);
const sha=b=>crypto.createHash('sha256').update(b).digest('hex');
assert.notEqual(sha(baseBytes),sha(candidateBytes));
const base=api.parsePolicy(baseBytes),candidate=api.parsePolicy(candidateBytes);
const runId='ba18acb2-6b23-4012-8d87-202612010001';
const modes={adaptation:'inherited',symbiogenesis:'specialized',morphogenesis:'morphogenesis',brain:'collective_roles'};
const all=new Set();
function evaluate(stage,count){
 const run=new api.BioLabResearchEvaluation(base,candidate,runId,modes,stage);
 let result,previous=0;
 do{result=run.advance();assert(result.ticks>previous&&result.ticks<=previous+4);previous=result.ticks;}while(!result.done);
 assert.equal(result.evaluationStage,stage);assert.equal(result.seedCount,count);assert.equal(result.ticks,count*400);assert.equal(result.autoActivate,false);
 for(const p of result.pairs){assert(!all.has(p.seed));all.add(p.seed);assert(p.baseline.popTicks>0&&p.candidate.popTicks>0);}
 return result;
}
const screen=evaluate('screen',2),heldout=evaluate('heldout',8);assert.equal(all.size,10);
// Record raw observations; Java applies the actual production gate separately.
const data={runId,baselineSha256:sha(baseBytes),candidateSha256:sha(candidateBytes),screen,heldout,autoActivate:false,promoted:false};
fs.writeFileSync(process.argv[5],JSON.stringify(data,null,2)+'\n');
console.log(JSON.stringify({result:'RESEARCH_TRAINED_CANDIDATE_ECOLOGY_OBSERVED',runId,worldTicks:8000,...data}));
