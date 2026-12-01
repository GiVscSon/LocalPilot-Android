"""Real BioLab world -> bounded on-policy cell replay -> existing Java PPO.
Research reward for this short smoke: clipped energy change, -1 on observed death.
Not an ecology improvement gate or an Android/device acceptance test.
"""
import pathlib, subprocess, tempfile, unittest, json, struct, shutil

ROOT=pathlib.Path(__file__).resolve().parents[1]
SHARED=ROOT/"shared/src/main/java"
HTML=ROOT/"app/src/main/assets/biolab/microcosm.html"

JS=r"""
const fs=require('fs'),assert=require('node:assert/strict');
let core=fs.readFileSync(process.argv[2],'utf8').split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const anchor='local,mask,a.offsets);';
assert.equal(core.split(anchor).length,2);
core=core.replace(anchor,'local,mask,a.offsets,a);');
const api=new Function(core+'\nreturn {World,seededRandom,getDefaultPolicy,policySource};')();
const policy=api.getDefaultPolicy(),w=new api.World(api.seededRandom('native-ppo-smoke-601'),policy);
fs.writeFileSync(process.argv[3],api.policySource.get(policy));
const tracked=new Map(w.cells.filter(Boolean).slice(0,32).map((cell,i)=>[cell,{id:i+1,steps:[],terminal:false,bootstrap:null}]));
const original=w.chooseAction;
w.chooseAction=function(food,hazard,kin,rivals,energy,light,mask,offsets,cell){
 const action=original.call(this,food,hazard,kin,rivals,energy,light,mask,offsets);
 const tr=tracked.get(cell);
 if(!tr||tr.terminal)return action;
 const obs=[Math.round(food*3)/3,Math.round(hazard*3)/3,kin/4,rivals/4,Math.round(Math.max(0,Math.min(1,energy/2.6))*3)/3,Math.round(light*3)/3,...Array(58).fill(0)].map(Math.fround);
 const fp=policy.forward(obs),offset=Array.from(offsets);
 const scores=Array.from(fp.logits,(v,i)=>mask&(1<<i)?v+offset[i]:-Infinity);
 const max=Math.max(...scores),exps=scores.map(v=>Math.exp(v-max)),sum=exps.reduce((a,b)=>a+b,0);
 if(w.time===9){tr.bootstrap={obs,mask,offset};return action;}
 tr.steps.push({tick:w.time,obs,mask,offset,action,logp:Math.log(exps[action]/sum),value:fp.value,before:energy,reward:0});
 return action;
};
for(let t=1;t<=9;t++){
 w.step({food:.52,stress:.26,mutation:.55});
 const living=new Set(w.cells.filter(Boolean));
 for(const [cell,tr] of tracked){
  if(tr.terminal||!tr.steps.length)continue;
  const last=tr.steps.at(-1);
  if(t===9&&tr.bootstrap)continue; // actual next observation is enough; no reward from the excluded step
  if(!living.has(cell)){last.reward=-1;tr.terminal=true;tr.bootstrap=null;}
  else if(last.tick===t)last.reward=Math.max(-1,Math.min(1,cell.energy-last.before));
 }
}
const result=[...tracked.values()].filter(tr=>tr.steps.length);
assert.ok(result.length>0&&result.every(tr=>tr.terminal||tr.bootstrap));
fs.writeFileSync(process.argv[4],JSON.stringify(result));
"""

JAVA=r"""
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.localpilot.shared.*;
public class BioLabPpoSmoke {
 static float[] vector(DataInputStream in,int n)throws IOException{
  float[] a=new float[n];for(int i=0;i<n;i++)a[i]=in.readFloat();return a;
 }
 static void mustReject(Runnable r){
  try{r.run();throw new AssertionError("invalid replay accepted");}
  catch(IllegalArgumentException expected){}
 }
 public static void main(String[] args)throws Exception{
  StudentPolicyNet model=StudentPolicyNet.load(Path.of(args[0]));
  String before=model.sha256();
  List<BioLabPpoReplay.Trajectory> ts=new ArrayList<>();
  int n=0;
  try(DataInputStream in=new DataInputStream(Files.newInputStream(Path.of(args[1])))){
   int count=in.readInt();
   for(int j=0;j<count;j++){
    long id=in.readLong();boolean dead=in.readBoolean();int len=in.readInt();
    List<BioLabPpoReplay.Step> ss=new ArrayList<>();
    for(int i=0;i<len;i++){
     long tick=in.readLong();float[] obs=vector(in,64);int mask=in.readInt();
     float[] offsets=vector(in,6);int action=in.readInt();double lp=in.readDouble();
     ss.add(new BioLabPpoReplay.Step(tick,obs,mask,offsets,action,lp,in.readFloat(),in.readFloat()));
    }
    float[] next=dead?null:vector(in,64);int mask=dead?0:in.readInt();
    float[] offsets=dead?null:vector(in,6);
    ts.add(new BioLabPpoReplay.Trajectory(id,ss,dead,next,mask,offsets));n+=len;
   }
   if(in.read()!=-1)throw new AssertionError("trailing test data");
  }
  var batch=new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,before,ts);
  var cfg=PpoGaeTrainer.DEFAULT;
  var targets=BioLabPpoReplay.computeTargets(model,batch,cfg);
  if(targets.rawAdvantages().length!=n||n<16)throw new AssertionError("missing real steps");
  mustReject(()->BioLabPpoReplay.computeTargets(model,new BioLabPpoReplay.Batch("NES",before,ts),cfg));
  mustReject(()->BioLabPpoReplay.computeTargets(model,new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,"0".repeat(64),ts),cfg));
  var first=ts.get(0);var row=first.steps().get(0);
  var wrong=new ArrayList<>(first.steps());
  wrong.set(0,new BioLabPpoReplay.Step(row.tick(),row.observation(),row.legalMask(),row.offsets(),row.action(),row.oldLogProb()-1,row.value(),row.reward()));
  var bad=new ArrayList<>(ts);
  bad.set(0,new BioLabPpoReplay.Trajectory(first.cellId(),wrong,first.terminal(),first.bootstrapObservation(),first.bootstrapMask(),first.bootstrapOffsets()));
  mustReject(()->BioLabPpoReplay.computeTargets(model,new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,before,bad),cfg));
  // Separate exact one-step terminal GAE check; not counted as real transitions.
  float[] obs=row.observation(),offset=row.offsets();
  var fp=BioLabPpoReplay.forward(model,obs,row.legalMask(),offset);
  var terminal=new BioLabPpoReplay.Step(1,obs,row.legalMask(),offset,row.action(),Math.log(fp.probs()[row.action()]),fp.value(),-1);
  var pair=List.of(new BioLabPpoReplay.Trajectory(1,List.of(terminal),true,null,0,null),new BioLabPpoReplay.Trajectory(2,List.of(terminal),true,null,0,null));
  var gae=BioLabPpoReplay.computeTargets(model,new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,before,pair),cfg);
  for(float a:gae.rawAdvantages())if(Math.abs(a-(-1-fp.value()))>1e-6)throw new AssertionError("cross-cell GAE");
  Path output=Path.of(args[2]);
  try{BioLabPpoTrainer.updateBioLabCandidate(model,batch,output.resolveSibling("wrong-name.bin"),cfg);throw new AssertionError("unsafe path");}catch(IOException expected){}
  var report=BioLabPpoTrainer.updateBioLabCandidate(model,batch,output,cfg);
  if(report.changedParameters()<=0||report.adamUpdates()<=0||!before.equals(model.sha256())||
     report.shaBefore().equals(report.shaAfter())||report.lastApproxKl()>cfg.targetKl()||
     !StudentPolicyNet.load(output).sha256().equals(report.shaAfter()))throw new AssertionError("candidate gate");
  System.out.println("BIOLAB_NATIVE_PPO_HOST_PASS realTransitions="+n+" changed="+report.changedParameters()+" adam="+report.adamUpdates()+" kl="+report.lastApproxKl()+" candidate="+report.shaAfter()+" activated=false");
 }
}
"""

class BioLabPpoSmoke(unittest.TestCase):
    def test_real_rollout_to_native_optimizer(self):
        for cmd in ("node","java","javac"):
            self.assertIsNotNone(shutil.which(cmd),cmd+" required")
        with tempfile.TemporaryDirectory() as temp:
            d=pathlib.Path(temp)
            (d/"rollout.cjs").write_text(JS,encoding="utf8")
            (d/"BioLabPpoSmoke.java").write_text(JAVA,encoding="utf8")
            weights=d/"starter.lps2"; raw=d/"rollout.json"; binary=d/"rollout.bin"
            subprocess.run(["node",str(d/"rollout.cjs"),str(HTML),str(weights),str(raw)],check=True,timeout=60)
            data=json.loads(raw.read_text())
            with binary.open("wb") as out:
                def pack(fmt,*args):out.write(struct.pack(">"+fmt,*args))
                def vec(values):pack("f"*len(values),*values)
                pack("i",len(data))
                for tr in data:
                    pack("q?i",tr["id"],tr["terminal"],len(tr["steps"]))
                    for s in tr["steps"]:
                        pack("q",s["tick"]);vec(s["obs"]);pack("i",s["mask"]);vec(s["offset"])
                        pack("idff",s["action"],s["logp"],s["value"],s["reward"])
                    if not tr["terminal"]:
                        b=tr["bootstrap"];vec(b["obs"]);pack("i",b["mask"]);vec(b["offset"])
            subprocess.run(["javac","--release","17","-sourcepath",str(SHARED),"-d",str(d),str(d/"BioLabPpoSmoke.java")],check=True,timeout=60)
            candidate=d/"biolab/models/candidates/biolab-smoke.lps2"
            subprocess.run(["java","-cp",str(d),"BioLabPpoSmoke",str(weights),str(binary),str(candidate)],check=True,timeout=120)
            self.assertEqual(candidate.stat().st_size,35120)

if __name__=="__main__":unittest.main()
