package org.localpilot.shared;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** One local, bounded, on-policy frozen collective rollout. No historical
 * journal is admitted. The common optimizer changes actor/critic heads only,
 * so the hidden projection and every frozen adapter delta stay invariant. */
public final class BioLabFrozenPpo {
 private BioLabFrozenPpo(){}
 public record Tail(float[] observation,int mask,float[] bias,float[] delta,int colony,int role){
  public Tail{observation=observation.clone();bias=bias.clone();delta=delta.clone();}
  @Override public float[] observation(){return observation.clone();}
  @Override public float[] bias(){return bias.clone();}
  @Override public float[] delta(){return delta.clone();}
 }
 public record Track(int lineage,List<BioLabLpbt2Store.Record> steps,Tail next){
  public Track{steps=List.copyOf(steps);}
 }
 public static final class Verified {
  private final BioLabPpoReplay.Batch replay;
  private final BioLabFrozenAdapterPpoContract.FrozenAdapterSnapshot snapshot;
  private final List<BioLabLpbt2Store.Record> rows;
  private Verified(BioLabPpoReplay.Batch replay,BioLabFrozenAdapterPpoContract.FrozenAdapterSnapshot snapshot,List<BioLabLpbt2Store.Record> rows){
   this.replay=replay;this.snapshot=snapshot;this.rows=List.copyOf(rows);
  }
  public byte[] snapshotSha(){return snapshot.sha256();}
  public byte[] snapshotBytes(){return snapshot.canonicalBytes();}
  public String policySha(){return replay.policySha();}
  public List<BioLabLpbt2Store.Record> records(){return rows;}
 }
 private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException("FROZEN_PPO: "+reason);}
 private static void stop(BooleanSupplier cancelled){if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException("STOP");}
 private static float[] combined(float[] bias,float[] delta){
  require(bias.length==6&&delta.length==6,"offset shape");float[] out=new float[6];
  for(int i=0;i<6;i++){require(Float.isFinite(bias[i])&&Math.abs(bias[i])<=3&&Float.isFinite(delta[i]),"offset values");out[i]=bias[i]+delta[i];}
  return out;
 }
 private static String key(int id,int colony,int role){return BioLabFrozenAdapterPpoContract.FrozenAdapterSnapshot.scopeKey(3,id,colony,role);}
 public static Verified verify(StudentPolicyNet base,Map<String,float[]> weights,List<Track> tracks,PpoGaeTrainer.Config cfg,BooleanSupplier cancelled)throws IOException{
  require(base!=null&&base.actionCount==6&&cfg!=null&&cancelled!=null,"model/config");
  require(weights!=null&&!weights.isEmpty()&&weights.size()<=288&&tracks!=null&&!tracks.isEmpty()&&tracks.size()<=32,"cohort limits");
  for(String k:weights.keySet())require(k!=null&&k.matches("(?:0:[1-9][0-9]*:0|1:[1-9][0-9]*:[0-3])"),"scope key");
  var snap=new BioLabFrozenAdapterPpoContract.FrozenAdapterSnapshot(weights);
  var manifest=new BioLabFrozenAdapterPpoContract.FrozenSnapshotManifest(base,snap,3,true);
  List<BioLabLpbt2Store.Record> records=new ArrayList<>();List<BioLabPpoReplay.Trajectory> replay=new ArrayList<>();Set<Integer> ids=new HashSet<>();
  boolean collective=false;
  for(Track tr:tracks){
   stop(cancelled);require(tr.lineage()>0&&ids.add(tr.lineage())&&!tr.steps().isEmpty()&&tr.steps().size()<=8,"trajectory identity/size");
   List<BioLabPpoReplay.Step> steps=new ArrayList<>();long last=-1;
   for(int i=0;i<tr.steps().size();i++){
    var r=tr.steps().get(i);stop(cancelled);
    require(r.lineageId==tr.lineage()&&r.nativeBackend&&r.frozenSnapshot&&r.adapterModeCode==3,"record identity/backend");
    require(weights.containsKey(key(r.lineageId,r.colonyId,r.roleId)),"missing explicit frozen scope");
    require(last<0||r.tick==last+1,"nonconsecutive decisions");last=r.tick;
    require(!r.terminal||i==tr.steps().size()-1&&tr.next()==null,"terminal placement");
    if(r.colonyId>0)for(float d:r.adapterDelta6())if(d!=0)collective=true;
    records.add(r);steps.add(new BioLabPpoReplay.Step(r.tick,Arrays.copyOf(r.obs6(),64),r.actionMask,
      combined(r.heritableLogitBias6(),r.adapterDelta6()),r.action,r.oldLogProb,r.criticValue,r.reward));
   }
   boolean terminal=tr.steps().get(tr.steps().size()-1).terminal;
   require(terminal==(tr.next()==null),"terminal/bootstrap");
   Tail t=tr.next();float[] obs=null,offset=null;int mask=0;
   if(t!=null){
    require(t.observation.length==6&&t.colony>=0&&t.role>=0&&t.role<=3&&weights.containsKey(key(tr.lineage(),t.colony,t.role)),"bootstrap scope");
    var eval=BioLabFrozenAdapterPpoContract.evaluateSharedPolicy(base,t.observation);
    var expected=snap.computeExpectedDelta6(3,tr.lineage(),t.colony,t.role,eval.proj4);
    require(t.delta.length==6,"bootstrap delta");
    for(int a=0;a<6;a++)require(Float.isFinite(t.delta[a])&&Math.abs(t.delta[a]-expected[a])<=1e-5,"bootstrap delta mismatch");
    obs=Arrays.copyOf(t.observation,64);offset=combined(t.bias,t.delta);mask=t.mask;
   }
   replay.add(new BioLabPpoReplay.Trajectory(tr.lineage(),steps,terminal,obs,mask,offset));
  }
  require(collective,"grow a colony with learned adapters before research");
  var chunk=new BioLabLpbt2Store.Chunk(1,BioLabLpbt2Store.FLAG_NATIVE_BACKEND|BioLabLpbt2Store.FLAG_ADAPTERS_FROZEN|BioLabLpbt2Store.FLAG_PPO_ELIGIBLE,
    manifest.basePolicySha256(),snap.sha256(),records);
  var verdict=BioLabFrozenAdapterPpoContract.validateBatchForPpo(List.of(chunk),manifest,null);
  require(verdict.accepted&&!verdict.autoActivateCandidate,verdict.reason);
  stop(cancelled);
  var batch=new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,base.sha256(),replay);
  BioLabPpoReplay.computeTargets(base,batch,cfg);stop(cancelled);
  return new Verified(batch,snap,records);
 }
 /** Bounded research combination of independently verified local cohorts.
  * Each cohort retains its original snapshot validation and bootstrap. Internal
  * trajectory IDs are namespaced, never merged by lineage across windows.
  * No historical journal admission or second optimizer. */
 public static PpoGaeTrainer.Report trainVerifiedCohorts(StudentPolicyNet base,List<Verified> cohorts,Path path,PpoGaeTrainer.Config cfg,BooleanSupplier cancelled)throws IOException{
  require(base!=null&&cfg!=null&&cancelled!=null&&cohorts!=null&&cohorts.size()==3,"three verified research cohorts");
  var batches=List.copyOf(cohorts);var digest=base.sha256();Set<String> snapshots=new HashSet<>();
  List<BioLabPpoReplay.Trajectory> combined=new ArrayList<>();long id=0;int total=0;long previousEnd=-1;
  for(var cohort:batches){
   stop(cancelled);require(digest.equals(cohort.policySha()),"cohort policy mismatch");
   require(snapshots.add(java.util.Base64.getEncoder().encodeToString(cohort.snapshotSha())),"duplicate snapshot");
   long first=Long.MAX_VALUE,last=-1;
   for(var tr:cohort.replay.trajectories()){
    for(var step:tr.steps()){first=Math.min(first,step.tick());last=Math.max(last,step.tick());total++;}
    combined.add(new BioLabPpoReplay.Trajectory(++id,tr.steps(),tr.terminal(),tr.bootstrapObservation(),tr.bootstrapMask(),tr.bootstrapOffsets()));
   }
   require(first>previousEnd&&last>=first,"overlapping or unordered cohorts");previousEnd=last;
  }
  require(total<=768,"research step limit");stop(cancelled);
  return BioLabPpoTrainer.updateCandidate(base,new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,digest,combined),path,cfg,cancelled,true);
 }
 public static PpoGaeTrainer.Report train(StudentPolicyNet base,Verified verified,Path path,PpoGaeTrainer.Config cfg,BooleanSupplier cancelled)throws IOException{
  require(verified!=null&&base.sha256().equals(verified.replay.policySha()),"verified policy mismatch");
  return BioLabPpoTrainer.updateCandidate(base,verified.replay,path,cfg,cancelled,true);
 }
}
