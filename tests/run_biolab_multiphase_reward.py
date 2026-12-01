"""Matched three-window frozen PPO, shared gate. No live policy mutation."""
import argparse, hashlib, json, pathlib, subprocess, tempfile
from run_biolab_reward_ablation import COLLECT,TRAIN,replace,write_rollout,gate,ROOT,HTML,SHARED

# Feasibility-selected training seed: original fixture has no learned colony at t80.
# Chosen before any candidate holdout evaluation. Not an unbiased population sample.
TRAIN_SEED='alpha'
PHASES=(80,180,240)
RUN_ID='dbe911a3-0cd3-4b9b-a231-202612010074'
# Each different snapshot is independently verified under the same starter.
MULTI=replace(TRAIN,'  Map<String,float[]> weights=', '  List<BioLabFrozenPpo.Verified> cohorts=new ArrayList<>();int total=0;\n  for(int phase=0;phase<3;phase++){\n  Map<String,float[]> weights=')
MULTI=replace(MULTI,'Path.of(args[1])))){','Path.of(args[1]+"-"+phase)))){')
MULTI=replace(MULTI,'  Path output=Path.of(args[2]);','''  cohorts.add(verified);total+=n;
  File dir=Path.of(args[3]+"-"+phase).toFile();
  var receipt=BioLabResearchMemory.appendFrozen(dir,before,verified,()->false);
  var journal=new BioLabLpbt2Store(dir).readAllChunks();
  if(receipt.written()!=n||journal.size()!=1||journal.get(0).isPpoEligible()||!Arrays.equals(journal.get(0).adapterStateSha256(),verified.snapshotSha()))throw new AssertionError("journal provenance");
  System.out.println("COHORT "+phase+" transitions="+n+" snapshot="+Base64.getEncoder().encodeToString(verified.snapshotSha()));
  }
  var config=PpoGaeTrainer.DEFAULT;var before=base.toBytes();
  Path output=Path.of(args[2]);''')
start=MULTI.index('  try{BioLabFrozenPpo.train(base,verified,output')
end=MULTI.index('  var after=',start)
MULTI=MULTI[:start]+r"""
  try{BioLabFrozenPpo.trainVerifiedCohorts(base,cohorts,output,config,()->true);throw new AssertionError("STOP ignored");}catch(java.util.concurrent.CancellationException expected){}
  if(Files.exists(output))throw new AssertionError("cancelled candidate");
  try{BioLabFrozenPpo.trainVerifiedCohorts(base,List.of(cohorts.get(0),cohorts.get(0),cohorts.get(2)),output,config,()->false);throw new AssertionError("duplicate cohort");}catch(IllegalArgumentException expected){}
  try{BioLabFrozenPpo.trainVerifiedCohorts(base,List.of(cohorts.get(1),cohorts.get(0),cohorts.get(2)),output,config,()->false);throw new AssertionError("unordered cohort");}catch(IllegalArgumentException expected){}
  if(Files.exists(output))throw new AssertionError("invalid cohort wrote candidate");
  var report=BioLabFrozenPpo.trainVerifiedCohorts(base,cohorts,output,config,()->false);
  if(report.eligibleSteps()!=total)throw new AssertionError("wrong combined size");
"""+MULTI[end:]
MULTI=replace(MULTI,'realTransitions="+n+" colonyDecisions="+colony+" adapted="+adapted+" changed=', 'realTransitions="+total+" changed=')

def verify_gate(d):
    from copy import deepcopy
    baseline=dict(popTicks=10000,stressPopTicks=5000,finalPopulation=100,effectiveRoots=50.)
    candidate=dict(popTicks=10600,stressPopTicks=5300,finalPopulation=100,effectiveRoots=50.)
    evidence={'runId':RUN_ID}
    for stage,prefix,n in [('screen','research',2),('heldout','heldout',8)]:
        evidence[stage]={'pairs':[dict(seed=f'{prefix}-{RUN_ID}-{i}',baseline=dict(baseline),candidate=dict(candidate)) for i in range(n)]}
    assert gate(d,evidence)['heldoutPassed']
    for key,value in [('finalPopulation',89),('effectiveRoots',44.9)]:
        bad=deepcopy(evidence);bad['heldout']['pairs'][0]['candidate'][key]=value
        assert not gate(d,bad)['heldoutPassed']
    print('SHARED_GATE_HARM_REGRESSION_PASS',flush=True)

def run(output,training_only=False):
    output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        d=pathlib.Path(tmp);verify_gate(d);java=d/'FrozenPpoSmoke.java';java.write_text(MULTI)
        weights=d/'starter.lps2';table=d/'table.bin';prefix=d/'rollout'
        subprocess.run(['javac','--release','17','-sourcepath',str(SHARED),'-d',str(d),str(java),str(ROOT/'tests/fixtures/biolab_reward_v4/BioLabRewardContract.java')],check=True,timeout=60)
        result=dict(format='MATCHED_MULTIPHASE_REWARD1',evaluationComplete=False,autoActivate=False,physicalDeviceVerified=False,trainingSeed=TRAIN_SEED,config=dict(food=.52,stress=.55,mutation=.55),cohorts=[],arms={})
        for i,tick in enumerate(PHASES):
            script=d/'rollout.cjs';script.write_text(replace(replace(replace(COLLECT,'i<120','i<'+str(tick)),'stress:.26','stress:.55'),'research-frozen-parity-714',TRAIN_SEED))
            raw=d/f'rollout-{i}.json';binary=pathlib.Path(str(prefix)+'-'+str(i))
            if i==0:
                subprocess.run(['node',str(script),str(HTML),str(weights),'extract'],check=True,timeout=60)
                subprocess.run(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(table)],check=True,timeout=60)
            subprocess.run(['node',str(script),str(HTML),str(weights),str(raw),str(table)],check=True,timeout=60)
            data=json.loads(raw.read_text());rows=[s for tr in data['trajectories'] for s in tr['steps']]
            assert data['startTick']==tick and all(tick<=r['tick']<=tick+9 for r in rows)
            write_rollout(binary,data)
            result['cohorts'].append(dict(startTick=tick,transitions=len(rows),births=sum(r['facts']['child']>0 for r in rows),shelter=sum(r['action']==3 for r in rows),stressShelter=sum(r['action']==3 and r['facts']['hazard']>=.25 for r in rows),meanHazard=sum(r['facts']['hazard'] for r in rows)/len(rows),rolloutSha256=hashlib.sha256(binary.read_bytes()).hexdigest()))
            print('COLLECTED',result['cohorts'][-1],flush=True)
        assert sum(c['births'] for c in result['cohorts'])>0 and sum(c['stressShelter'] for c in result['cohorts'][1:])>0
        candidates={}
        for arm in ['old','v4']:
            candidate=d/arm/'biolab/models/candidates/biolab-multiphase.lps2';private=d/arm/'research-private'
            for i in range(3):pathlib.Path(str(private)+'-'+str(i)).mkdir(parents=True)
            log=subprocess.check_output(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(prefix),str(candidate),str(private),arm],text=True,timeout=120).strip();print(arm,log,flush=True)
            candidates[arm]=candidate;result['arms'][arm]=dict(training=log,candidateSha256=hashlib.sha256(candidate.read_bytes()).hexdigest())
            for i,c in enumerate(result['cohorts']):assert hashlib.sha256(pathlib.Path(str(prefix)+'-'+str(i)).read_bytes()).hexdigest()==c['rolloutSha256']
        a,b=(result['arms'][k] for k in ['old','v4']);assert a['candidateSha256']!=b['candidateSha256'];assert a['training'].split('adam=')[1].split()[0]==b['training'].split('adam=')[1].split()[0]
        assert [x for x in a['training'].splitlines() if x.startswith('COHORT ')]==[x for x in b['training'].splitlines() if x.startswith('COHORT ')]
        output.write_text(json.dumps(result,indent=2)+'\n');print('MULTIPHASE_TRAINING_PASS',flush=True)
        if training_only:return
        evaluator=d/'evaluate.cjs';evaluator.write_text(replace((ROOT/'tests/research_candidate_holdout.cjs').read_text(),'ba18acb2-6b23-4012-8d87-202612010001',RUN_ID))
        for arm,candidate in candidates.items():
            raw=d/(arm+'.json');subprocess.run(['node',str(evaluator),str(HTML),str(weights),str(candidate),str(raw)],check=True,timeout=900,stdout=subprocess.DEVNULL)
            evidence=json.loads(raw.read_text());verdict=gate(d,evidence);result['arms'][arm].update(evaluation=evidence,gate=verdict);print(arm,verdict,flush=True);output.write_text(json.dumps(result,indent=2)+'\n')
        a,b=(result['arms'][k]['evaluation'] for k in ['old','v4'])
        for stage in ['screen','heldout']:
            for p,q in zip(a[stage]['pairs'],b[stage]['pairs']):assert p['seed']==q['seed'] and p['baseline']==q['baseline']
        result['evaluationComplete']=True;output.write_text(json.dumps(result,indent=2)+'\n');print('MULTIPHASE_MATCHED_REWARD_PASS',flush=True)

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--output',type=pathlib.Path,required=True);p.add_argument('--training-only',action='store_true');a=p.parse_args();run(a.output,a.training_only)
