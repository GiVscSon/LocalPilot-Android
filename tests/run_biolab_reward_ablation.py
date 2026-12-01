"""Matched host-only V4 reward experiment using the production frozen PPO.
Never modifies the live policy, production reward, or persistent user journal.
"""
import argparse, hashlib, json, pathlib, re, struct, subprocess, tempfile
from test_biolab_frozen_ppo import JS, JAVA, ROOT, HTML, SHARED

def replace(s,a,b):
    if s.count(a)!=1: raise RuntimeError('Fixture version changed: '+a[:60])
    return s.replace(a,b)

COLLECT=replace(JS,'let output;for(let i=1;i<=9;i++){output=rollout.advance();assert.equal(output.index,i);}',r'''
const facts=new Map(),births=new Map(),brain=rollout.world.brain;
const birth=brain.birth,choose=rollout.world.chooseAction;
brain.birth=function(parent,child){
 const key=parent.lineage.id+':'+rollout.world.time;assert(!births.has(key));
 births.set(key,{energy:child.energy,id:child.lineage.id});return birth.call(this,parent,child);
};
rollout.world.chooseAction=function(food,hazard,kin,rivals,energy,light,mask,offsets,cell){
 const action=choose.call(this,food,hazard,kin,rivals,energy,light,mask,offsets,cell);
 const tr=rollout.rows.get(cell);
 if(tr&&!tr.terminal&&rollout.index<=8){const row=tr.steps.at(-1);assert.equal(row.tick,this.time);facts.set(row,{before:energy,food,hazard});}
 return action;
};
let output;
for(let i=1;i<=9;i++){
 output=rollout.advance();assert.equal(output.index,i);if(i===9)continue;
 const living=new Set(rollout.world.cells.filter(Boolean));
 for(const [cell,tr] of rollout.rows){const row=tr.steps.at(-1);if(!row||row.tick!==rollout.world.time)continue;
  const f=facts.get(row),b=births.get(tr.id+':'+row.tick);assert(f);if(b)assert.equal(row.action,4);
  Object.assign(f,{alive:living.has(cell),after:living.has(cell)?cell.energy:0,child:b?.energy||0,childId:b?.id||0});}
}
for(const tr of output.trajectories)for(const row of tr.steps){row.facts=facts.get(row);assert(typeof row.facts.alive==='boolean');}
''')
TRAIN=replace(JAVA,'var row=new BioLabLpbt2Store.Record(tick,id,cid,role,mask,action,terminal&&j==len-1,true,true,3,v(in,6),v(in,6),v(in,6),v(in,6),in.readFloat(),in.readFloat(),in.readFloat());',r'''
     float[] obs=v(in,6),offset=v(in,6),delta=v(in,6),probs=v(in,6);
     float lp=in.readFloat(),critic=in.readFloat(),reward=in.readFloat();
     boolean alive=in.readBoolean();float before=in.readFloat(),after=in.readFloat(),child=in.readFloat(),food=in.readFloat(),hazard=in.readFloat();int childId=in.readInt();
     boolean dead=terminal&&j==len-1;
     if(alive==dead||!Float.isFinite(before)||!Float.isFinite(after)||!Float.isFinite(child)||!Float.isFinite(food)||!Float.isFinite(hazard)||before<0||after<0||child<0||food<0||food>1||hazard<0||hazard>1||((child>0)!=(childId>0))||child>0&&action!=4)throw new AssertionError("invalid reward facts");
     float expected=dead?-1:Math.max(-1,Math.min(1,after-before));
     if(Math.abs(expected-reward)>1e-6)throw new AssertionError("old reward mismatch");
     if(args[4].equals("v4"))reward=BioLabRewardContract.computeV4(alive,action,before,after,child,food,hazard);
     var row=new BioLabLpbt2Store.Record(tick,id,cid,role,mask,action,dead,true,true,3,obs,offset,delta,probs,lp,critic,reward);
''')


GATE_JAVA=r"""
import java.io.*;import java.util.*;import org.localpilot.shared.ResearchCoordinator;
public class RewardGate {
 static ResearchCoordinator.Arm arm(DataInputStream in)throws IOException{return new ResearchCoordinator.Arm(in.readLong(),in.readLong(),in.readInt(),in.readDouble());}
 static List<ResearchCoordinator.Pair> pairs(DataInputStream in,int n)throws IOException{var rows=new ArrayList<ResearchCoordinator.Pair>();for(int i=0;i<n;i++)rows.add(new ResearchCoordinator.Pair(in.readUTF(),arm(in),arm(in)));return rows;}
 public static void main(String[] args)throws Exception{try(var in=new DataInputStream(new FileInputStream(args[0]))){String id=in.readUTF();var screen=pairs(in,ResearchCoordinator.TEST_SEEDS);var held=pairs(in,ResearchCoordinator.HELDOUT_SEEDS);if(in.read()!=-1)throw new AssertionError("trailing evidence");var first=ResearchCoordinator.evaluate(screen);var second=ResearchCoordinator.evaluateHeldout(id,screen,held);if(first.autoActivate()||second.autoActivate())throw new AssertionError("activation");System.out.println(first.diagnosticPass()+" "+second.passed()+" "+second.reason()+" "+second.meanPopulationGain()+" "+second.meanStressGain()+" "+second.positivePairs());}}
}
"""

def gate(d,evidence):
    src=d/'RewardGate.java';src.write_text(GATE_JAVA)
    subprocess.run(['javac','--release','17','-sourcepath',str(SHARED),'-d',str(d),str(src)],check=True,timeout=60)
    raw=d/'gate.bin'
    with raw.open('wb') as out:
        def utf(s):
            b=s.encode('ascii');out.write(struct.pack('>H',len(b))+b)
        utf(evidence['runId'])
        for stage,count in [('screen',2),('heldout',8)]:
            rows=evidence[stage]['pairs'];assert len(rows)==count
            for p in rows:
                utf(p['seed'])
                for key in ['baseline','candidate']:
                    a=p[key];out.write(struct.pack('>qqid',a['popTicks'],a['stressPopTicks'],a['finalPopulation'],a['effectiveRoots']))
    screen,held,reason,gain,stress,wins=subprocess.check_output(['java','-cp',str(d),'RewardGate',str(raw)],text=True,timeout=30).split()
    return dict(screenPassed=screen=='true',heldoutPassed=held=='true',reason=reason,meanGain=float(gain),meanStressGain=float(stress),wins=int(wins),autoActivate=False,promoted=False)

def write_rollout(binary,data):
    with binary.open('wb') as out:
        def pack(fmt,*args):out.write(struct.pack('>'+fmt,*args))
        def vec(values):pack('f'*len(values),*values)
        pack('i',len(data['snapshot']))
        for key,w in data['snapshot']:
            b=key.encode('ascii');pack('H',len(b));out.write(b);vec(w)
        pack('i',len(data['trajectories']))
        for tr in data['trajectories']:
            pack('i?i',tr['id'],tr['terminal'],len(tr['steps']))
            for s in tr['steps']:
                pack('iiiii',s['tick'],s['colonyId'],s['roleId'],s['mask'],s['action']);vec(s['obs'][:6]);vec(s['offset']);vec(s['adapterDelta']);vec(s['probs']);pack('fff',s['logp'],s['value'],s['reward']);f=s['facts'];pack('?fffffi',f['alive'],f['before'],f['after'],f['child'],f['food'],f['hazard'],f['childId'])
            if not tr['terminal']:
                b=tr['bootstrap'];vec(b['obs'][:6]);pack('i',b['mask']);vec(b['offset']);vec(b['adapterDelta']);pack('ii',b['colonyId'],b['roleId'])

def run(output, training_only=False):
    with tempfile.TemporaryDirectory() as tmp:
        d=pathlib.Path(tmp);script=d/'rollout.cjs';script.write_text(COLLECT);java=d/'FrozenPpoSmoke.java';java.write_text(TRAIN)
        weights=d/'starter.lps2';table=d/'table.bin';raw=d/'rollout.json';binary=d/'rollout.bin'
        subprocess.run(['node',str(script),str(HTML),str(weights),'extract'],check=True,timeout=60)
        subprocess.run(['javac','--release','17','-sourcepath',str(SHARED),'-d',str(d),str(java),str(ROOT/'tests/fixtures/biolab_reward_v4/BioLabRewardContract.java')],check=True,timeout=60)
        subprocess.run(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(table)],check=True,timeout=60)
        subprocess.run(['node',str(script),str(HTML),str(weights),str(raw),str(table)],check=True,timeout=60)
        data=json.loads(raw.read_text());rows=[s for t in data['trajectories'] for s in t['steps']];births=sum(s['facts']['child']>0 for s in rows)
        print('COLLECTED',len(rows),'actual births',births,flush=True)
        write_rollout(binary,data)
        result={'evaluationComplete':False,'format':'MATCHED_REWARD_ABLATION1','rolloutSha256':hashlib.sha256(raw.read_bytes()).hexdigest(),'transitions':len(rows),'births':births,'autoActivate':False,'physicalDeviceVerified':False,'arms':{}}
        candidates={}
        for key in ['old','v4']:
            candidate=d/key/'biolab/models/candidates/biolab-reward.lps2';private=d/key/'research-private';private.mkdir(parents=True)
            log=subprocess.check_output(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(binary),str(candidate),str(private),key],text=True,timeout=120).strip();print(key,log,flush=True)
            candidates[key]=candidate
            result['arms'][key]={'training':log,'candidateSha256':hashlib.sha256(candidate.read_bytes()).hexdigest()}
        a,b=(result['arms'][k] for k in ['old','v4']);assert a['candidateSha256']!=b['candidateSha256'];assert a['training'].split('adam=')[1].split()[0]==b['training'].split('adam=')[1].split()[0]
        output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps(result,indent=2)+'\n');print('MATCHED_REWARD_TRAINING_PASS',flush=True)
        if training_only:return
        # New fixed seed namespace, disjoint from prior diagnostic/holdout runs.
        evaluator=d/'reward_holdout.cjs';evaluator.write_text(replace((ROOT/'tests/research_candidate_holdout.cjs').read_text(),"ba18acb2-6b23-4012-8d87-202612010001","c71d0bad-9b5e-4a9e-8730-202612010073"))
        for key,candidate in candidates.items():
            evidence=d/(key+'.json');subprocess.run(['node',str(evaluator),str(HTML),str(weights),str(candidate),str(evidence)],check=True,timeout=900,stdout=subprocess.DEVNULL)
            a=json.loads(evidence.read_text())
            verdict=gate(d,a);result['arms'][key].update(evaluation=a,gate=verdict,meanGain=verdict['meanGain'],meanStressGain=verdict['meanStressGain'],wins=verdict['wins']);print(key,'heldout gate',verdict,flush=True)
            output.write_text(json.dumps(result,indent=2)+'\n')
        a,b=(result['arms'][k] for k in ['old','v4'])
        for stage in ['screen','heldout']:
            for p,q in zip(a['evaluation'][stage]['pairs'],b['evaluation'][stage]['pairs']):assert p['seed']==q['seed'] and p['baseline']==q['baseline']
        result['evaluationComplete']=True
        output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps(result,indent=2)+'\n');print('MATCHED_REWARD_ABLATION_PASS',flush=True)

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--output',type=pathlib.Path,required=True);p.add_argument('--training-only',action='store_true');a=p.parse_args();run(a.output,a.training_only)
