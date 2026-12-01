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
const core=fs.readFileSync(process.argv[2],'utf8').split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const api=new Function(core+'\nreturn {World,seededRandom,getDefaultPolicy,policySource,nativePolicyTables,BioLabTrainingRollout};')();
const policy=api.getDefaultPolicy(),w=new api.World(api.seededRandom('native-ppo-smoke-601'),policy);
fs.writeFileSync(process.argv[3],api.policySource.get(policy));
if(process.argv[4]==='extract')process.exit(0);
const saved=JSON.stringify(w.exportState());
assert.throws(()=>new api.BioLabTrainingRollout(w,{food:.52,stress:.26,mutation:.55}));
const bytes=fs.readFileSync(process.argv[5]);assert.equal(bytes.length,153600);
api.nativePolicyTables.set(policy,Float32Array.from({length:38400},(_,i)=>bytes.readFloatBE(i*4)));
const rollout=new api.BioLabTrainingRollout(w,{food:.52,stress:.26,mutation:.55});
let output;
for(let i=1;i<=9;i++){output=rollout.advance();assert.equal(output.index,i);}
assert.equal(JSON.stringify(w.exportState()),saved,'live world changed');
assert.ok(output.nativeDecisions>0,'actual native decisions');
const result=output.trajectories;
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
  if(args.length==2){Files.write(Path.of(args[1]),BioLabNativePolicy.compute(model,()->false));return;}
  String before=model.sha256();
  List<BioLabPpoReplay.Trajectory> ts=new ArrayList<>();
  List<BioLabLpbt2Store.Record> diagnostic=new ArrayList<>();
  int n=0;
  try(DataInputStream in=new DataInputStream(Files.newInputStream(Path.of(args[1])))){
   int count=in.readInt();
   for(int j=0;j<count;j++){
    long id=in.readLong();boolean dead=in.readBoolean();int len=in.readInt();
    List<BioLabPpoReplay.Step> ss=new ArrayList<>();
    for(int i=0;i<len;i++){
     long tick=in.readLong();float[] obs=vector(in,64);int mask=in.readInt();
     float[] offsets=vector(in,6);int action=in.readInt();double lp=in.readDouble();
     float critic=in.readFloat(),reward=in.readFloat();
     int colony=in.readInt(),role=in.readInt();float[] probs=vector(in,6);
     var forward=BioLabPpoReplay.forward(model,obs,mask,offsets);
     for(int a=0;a<6;a++)if(Math.abs(probs[a]-forward.probs()[a])>2e-6)throw new AssertionError("native distribution");
     ss.add(new BioLabPpoReplay.Step(tick,obs,mask,offsets,action,lp,critic,reward));
     diagnostic.add(new BioLabLpbt2Store.Record(Math.toIntExact(tick),Math.toIntExact(id),colony,role,
       mask,action,dead&&i==len-1,true,false,0,Arrays.copyOf(obs,6),offsets,new float[6],probs,(float)lp,critic,reward));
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
  File privateDir=Path.of(args[2]).getParent().getParent().getParent().getParent().resolve("research-fixture").toFile();
  if(!privateDir.mkdirs())throw new IOException("isolated fixture");
  var receipt=BioLabResearchMemory.append(privateDir,model.toBytes(),diagnostic,()->false);
  var store=new BioLabLpbt2Store(privateDir);
  long length=store.logFile().length();
  if(receipt.sessionId()!=1||receipt.written()!=n||receipt.totalRecords()!=n)throw new AssertionError("LPBT2 receipt");
  var persisted=store.readAllChunks();
  if(persisted.size()!=1||persisted.get(0).isPpoEligible()||persisted.get(0).isAdaptersFrozen()||
    persisted.get(0).records().size()!=n||
    !Arrays.equals(persisted.get(0).policySha256(),BioLabLpbt2Store.sha256(model.toBytes())))throw new AssertionError("LPBT2 domain/provenance");
  for(int i=0;i<n;i++){
    var a=diagnostic.get(i);var b=persisted.get(0).records().get(i);
    if(a.tick!=b.tick||a.lineageId!=b.lineageId||a.colonyId!=b.colonyId||a.roleId!=b.roleId||
       a.terminal!=b.terminal||a.oldLogProb!=b.oldLogProb||a.criticValue!=b.criticValue||
       !Arrays.equals(a.probs6(),b.probs6())||b.frozenSnapshot)throw new AssertionError("LPBT2 readback");
  }
  try{BioLabResearchMemory.append(privateDir,model.toBytes(),diagnostic,()->true);throw new AssertionError("STOP write");}
  catch(java.util.concurrent.CancellationException expected){}
  if(store.logFile().length()!=length)throw new AssertionError("STOP mutated journal");
  var reopened=BioLabResearchMemory.append(privateDir,model.toBytes(),diagnostic,()->false);
  if(reopened.sessionId()!=2||reopened.totalRecords()!=2L*n)throw new AssertionError("session persistence");
  System.out.println("BIOLAB_RESEARCH_LPBT2_HOST_PASS realTransitions="+n+" stored="+reopened.totalRecords()+" autoActivate=false ppoEligible=false");
  Path output=Path.of(args[2]);
  try{BioLabPpoTrainer.updateBioLabCandidate(model,batch,output.resolveSibling("wrong-name.bin"),cfg);throw new AssertionError("unsafe path");}catch(IOException expected){}
  try{BioLabPpoTrainer.updateBioLabCandidate(model,batch,output,cfg,()->true);throw new AssertionError("STOP");}catch(IllegalStateException expected){}
  if(Files.exists(output))throw new AssertionError("cancelled candidate saved");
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
            table=d/"native-table.bin"
            subprocess.run(["node",str(d/"rollout.cjs"),str(HTML),str(weights),"extract"],check=True,timeout=60)
            subprocess.run(["javac","--release","17","-sourcepath",str(SHARED),"-d",str(d),str(d/"BioLabPpoSmoke.java")],check=True,timeout=60)
            subprocess.run(["java","-cp",str(d),"BioLabPpoSmoke",str(weights),str(table)],check=True,timeout=60)
            subprocess.run(["node",str(d/"rollout.cjs"),str(HTML),str(weights),str(raw),str(table)],check=True,timeout=60)
            data=json.loads(raw.read_text())
            with binary.open("wb") as out:
                def pack(fmt,*args):out.write(struct.pack(">"+fmt,*args))
                def vec(values):pack("f"*len(values),*values)
                pack("i",len(data))
                for tr in data:
                    pack("q?i",tr["id"],tr["terminal"],len(tr["steps"]))
                    for s in tr["steps"]:
                        pack("q",s["tick"]);vec(s["obs"]);pack("i",s["mask"]);vec(s["offset"])
                        pack("idffii",s["action"],s["logp"],s["value"],s["reward"],s["colonyId"],s["roleId"]);vec(s["probs"])
                    if not tr["terminal"]:
                        b=tr["bootstrap"];vec(b["obs"]);pack("i",b["mask"]);vec(b["offset"])
            candidate=d/"biolab/models/candidates/biolab-smoke.lps2"
            subprocess.run(["java","-cp",str(d),"BioLabPpoSmoke",str(weights),str(binary),str(candidate)],check=True,timeout=120)
            self.assertEqual(candidate.stat().st_size,35120)

if __name__=="__main__":unittest.main()
