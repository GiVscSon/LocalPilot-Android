"""Real v7 collective ecology -> freeze copy -> scoped LPFS -> common head-only PPO.
No synthetic biological experience, no historical journal admission, no Android claim.
"""
import pathlib, subprocess, tempfile, unittest, json, struct
ROOT=pathlib.Path(__file__).resolve().parents[1]
SHARED=ROOT/'shared/src/main/java'
HTML=ROOT/'app/src/main/assets/biolab/microcosm.html'
JS=r'''
const fs=require('fs'),assert=require('node:assert/strict');
const core=fs.readFileSync(process.argv[2],'utf8').split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const api=new Function(core+'\nreturn {World,seededRandom,getDefaultPolicy,policySource,nativePolicyTables,BioLabTrainingRollout,resetAdaptation,resetSymbiogenesis,resetMorphogenesis,resetCollectiveBrain,phasedConfig};')();
const policy=api.getDefaultPolicy(),w=new api.World(api.seededRandom('research-frozen-parity-714'),policy);
fs.writeFileSync(process.argv[3],api.policySource.get(policy));
if(process.argv[4]==='extract')process.exit(0);
const bytes=fs.readFileSync(process.argv[5]);assert.equal(bytes.length,153600);
api.nativePolicyTables.set(policy,Float32Array.from({length:38400},(_,i)=>bytes.readFloatBE(i*4)));
const cfg={food:.52,stress:.26,mutation:.55};
api.resetAdaptation(w,'inherited');api.resetSymbiogenesis(w,'specialized');api.resetMorphogenesis(w,'morphogenesis');api.resetCollectiveBrain(w,'collective_roles');
for(let i=0;i<120;i++)w.step(api.phasedConfig(cfg,w.time));
const saved=JSON.stringify(w.exportState());
assert.throws(()=>new api.BioLabTrainingRollout(w,cfg));
const rollout=new api.BioLabTrainingRollout(w,cfg,true,true);
const initial=new Map([...rollout.world.brain.records].map(([k,v])=>[k,v.b.slice()]));
let output;for(let i=1;i<=9;i++){output=rollout.advance();assert.equal(output.index,i);}
assert.equal(JSON.stringify(w.exportState()),saved,'live world changed');
for(const [key,weights] of initial)assert.deepEqual(rollout.world.brain.records.get(key).b,weights);
for(const [key,p] of rollout.world.brain.records)if(!initial.has(key))assert(p.b.every(x=>x===0),'new scope mutated');
assert.equal(output.frozen,true);assert.equal(output.adapterMode,3);assert(output.nativeDecisions>0);
assert(output.trajectories.flatMap(x=>x.steps).some(s=>s.colonyId>0&&s.adapterDelta.some(x=>x!==0)));
fs.writeFileSync(process.argv[4],JSON.stringify(output));
'''
JAVA=r'''
import java.io.*;import java.nio.file.*;import java.util.*;import org.localpilot.shared.*;
public class FrozenPpoSmoke {
 static float[] v(DataInputStream in,int n)throws Exception{float[] f=new float[n];for(int i=0;i<n;i++)f[i]=in.readFloat();return f;}
 public static void main(String[] args)throws Exception{
  StudentPolicyNet base=StudentPolicyNet.load(Path.of(args[0]));
  if(args.length==2){Files.write(Path.of(args[1]),BioLabNativePolicy.compute(base,()->false));return;}
  Map<String,float[]> weights=new HashMap<>();List<BioLabFrozenPpo.Track> tracks=new ArrayList<>();int n=0,colony=0,adapted=0;
  try(var in=new DataInputStream(Files.newInputStream(Path.of(args[1])))){
   int keys=in.readInt();for(int i=0;i<keys;i++)weights.put(in.readUTF(),v(in,24));
   int count=in.readInt();for(int t=0;t<count;t++){
    int id=in.readInt();boolean terminal=in.readBoolean();int len=in.readInt();List<BioLabLpbt2Store.Record> rows=new ArrayList<>();
    for(int j=0;j<len;j++){
     int tick=in.readInt(),cid=in.readInt(),role=in.readInt(),mask=in.readInt(),action=in.readInt();
     var row=new BioLabLpbt2Store.Record(tick,id,cid,role,mask,action,terminal&&j==len-1,true,true,3,v(in,6),v(in,6),v(in,6),v(in,6),in.readFloat(),in.readFloat(),in.readFloat());
     rows.add(row);n++;if(cid>0)colony++;for(float d:row.adapterDelta6())if(d!=0){adapted++;break;}
    }
    BioLabFrozenPpo.Tail next=terminal?null:new BioLabFrozenPpo.Tail(v(in,6),in.readInt(),v(in,6),v(in,6),in.readInt(),in.readInt());
    tracks.add(new BioLabFrozenPpo.Track(id,rows,next));
   }if(in.read()!=-1)throw new AssertionError("trailing bytes");
  }
  var config=PpoGaeTrainer.DEFAULT;var before=base.toBytes();
  var verified=BioLabFrozenPpo.verify(base,weights,tracks,config,()->false);
  if(n<128||colony==0||adapted==0)throw new AssertionError("no real adapted cohort");
  var missing=new HashMap<>(weights);var row=tracks.get(0).steps().get(0);
  missing.remove(BioLabFrozenAdapterPpoContract.FrozenAdapterSnapshot.scopeKey(3,row.lineageId,row.colonyId,row.roleId));
  try{BioLabFrozenPpo.verify(base,missing,tracks,config,()->false);throw new AssertionError("missing frozen scope accepted");}catch(IllegalArgumentException expected){}
  Path output=Path.of(args[2]);
  try{BioLabFrozenPpo.train(base,verified,output,config,()->true);throw new AssertionError("STOP ignored");}catch(IllegalStateException expected){}
  if(Files.exists(output))throw new AssertionError("cancelled candidate");
  File dir=Path.of(args[3]).toFile();
  var receipt=BioLabResearchMemory.appendFrozen(dir,before,verified,()->false);
  var journal=new BioLabLpbt2Store(dir).readAllChunks();
  if(receipt.written()!=n||journal.size()!=1||!journal.get(0).isAdaptersFrozen()||journal.get(0).isPpoEligible()||
      !Arrays.equals(journal.get(0).adapterStateSha256(),verified.snapshotSha()))throw new AssertionError("journal admission");
  try(var paths=Files.list(dir.toPath().resolve("biolab-lpbt2/snapshots"))){if(paths.count()!=2)throw new AssertionError("snapshot evidence missing");}
  var report=BioLabFrozenPpo.train(base,verified,output,config,()->false);
  var after=StudentPolicyNet.load(output).toBytes();
  // LPS2 header + w1/b1/w2/b2 exactly unchanged.
  int hiddenEnd=20+4*(4096+64+4096+64);
  if(!Arrays.equals(before,base.toBytes())||!Arrays.equals(Arrays.copyOf(before,hiddenEnd),Arrays.copyOf(after,hiddenEnd))||
      report.changedParameters()<=0||report.adamUpdates()<=0||report.lastApproxKl()>config.targetKl()||report.shaBefore().equals(report.shaAfter()))throw new AssertionError("frozen trainer invariant");
  System.out.println("BIOLAB_FROZEN_PPO_HOST_PASS realTransitions="+n+" colonyDecisions="+colony+" adapted="+adapted+" changed="+report.changedParameters()+" adam="+report.adamUpdates()+" kl="+report.lastApproxKl()+" hiddenUnchanged=true activated=false candidate="+report.shaAfter());
 }
}
'''
class FrozenPpoSmoke(unittest.TestCase):
    def test_real_frozen_colonies(self):
        with tempfile.TemporaryDirectory() as temp:
            d=pathlib.Path(temp);(d/'rollout.cjs').write_text(JS);(d/'FrozenPpoSmoke.java').write_text(JAVA)
            weights=d/'starter.lps2'; raw=d/'rollout.json'; binary=d/'rollout.bin';table=d/'native-table.bin'
            subprocess.run(['node',str(d/'rollout.cjs'),str(HTML),str(weights),'extract'],check=True,timeout=60)
            subprocess.run(['javac','--release','17','-sourcepath',str(SHARED),'-d',str(d),str(d/'FrozenPpoSmoke.java')],check=True,timeout=60)
            subprocess.run(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(table)],check=True,timeout=60)
            subprocess.run(['node',str(d/'rollout.cjs'),str(HTML),str(weights),str(raw),str(table)],check=True,timeout=60)
            data=json.loads(raw.read_text())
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
                        pack('iiiii',s['tick'],s['colonyId'],s['roleId'],s['mask'],s['action']);vec(s['obs'][:6]);vec(s['offset']);vec(s['adapterDelta']);vec(s['probs']);pack('fff',s['logp'],s['value'],s['reward'])
                    if not tr['terminal']:
                        b=tr['bootstrap'];vec(b['obs'][:6]);pack('i',b['mask']);vec(b['offset']);vec(b['adapterDelta']);pack('ii',b['colonyId'],b['roleId'])
            candidate=d/'biolab/models/candidates/biolab-frozen-smoke.lps2';private=d/'research-private';private.mkdir()
            subprocess.run(['java','-cp',str(d),'FrozenPpoSmoke',str(weights),str(binary),str(candidate),str(private)],check=True,timeout=120)
            self.assertEqual(candidate.stat().st_size,35120)
            # A separate host experiment always evaluates all eight independent
            # pairs for scientific reporting, even if the mobile screen rejects.
            # Nothing is activated, and no improvement is asserted.
            evidence=d/'heldout.json'
            subprocess.run(['node',str(ROOT/'tests/research_candidate_holdout.cjs'),str(HTML),str(weights),str(candidate),str(evidence)],check=True,timeout=300)
            result=json.loads(evidence.read_text())
            self.assertEqual(len(result['screen']['pairs']),2)
            self.assertEqual(len(result['heldout']['pairs']),8)
            self.assertFalse(result['autoActivate'])
            self.assertFalse(result['promoted'])
            # Pass the actual world measurements to the shared Java gate.
            # Do not implement an alternative gate in the test.
            gate=d/'HoldoutGate.java'
            gate.write_text(r"""
import java.io.*;import java.util.*;import org.localpilot.shared.ResearchCoordinator;
public class HoldoutGate {
 static ResearchCoordinator.Arm arm(DataInputStream in)throws IOException{return new ResearchCoordinator.Arm(in.readLong(),in.readLong(),in.readInt(),in.readDouble());}
 static List<ResearchCoordinator.Pair> pairs(DataInputStream in,int n)throws IOException{var out=new ArrayList<ResearchCoordinator.Pair>();for(int i=0;i<n;i++)out.add(new ResearchCoordinator.Pair(in.readUTF(),arm(in),arm(in)));return out;}
 public static void main(String[] args)throws Exception{try(var in=new DataInputStream(new FileInputStream(args[0]))){String id=in.readUTF();var screen=pairs(in,2);var held=pairs(in,8);if(in.read()!=-1)throw new AssertionError("trailing evidence");var first=ResearchCoordinator.evaluate(screen);var second=ResearchCoordinator.evaluateHeldout(id,screen,held);if(first.autoActivate()||second.autoActivate())throw new AssertionError("activation");System.out.println("RESEARCH_ACTUAL_CANDIDATE_GATE screen="+first.diagnosticPass()+" heldout="+second.passed()+" reason="+second.reason()+" positive="+second.positivePairs()+" meanPopulationGain="+second.meanPopulationGain()+" meanStressGain="+second.meanStressGain()+" promoted=false");}}
}
""")
            rawgate=d/'heldout.bin'
            with rawgate.open('wb') as out:
                def utf(s):
                    b=s.encode('ascii');out.write(struct.pack('>H',len(b))+b)
                utf(result['runId'])
                for stage in ('screen','heldout'):
                    for pair in result[stage]['pairs']:
                        utf(pair['seed'])
                        for key in ('baseline','candidate'):
                            a=pair[key];out.write(struct.pack('>qqid',a['popTicks'],a['stressPopTicks'],a['finalPopulation'],a['effectiveRoots']))
            subprocess.run(['javac','--release','17','-sourcepath',str(SHARED),'-d',str(d),str(gate)],check=True,timeout=60)
            subprocess.run(['java','-cp',str(d),'HoldoutGate',str(rawgate)],check=True,timeout=30)
if __name__=='__main__':unittest.main()
