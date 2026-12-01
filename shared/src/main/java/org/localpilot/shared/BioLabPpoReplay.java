package org.localpilot.shared;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * BioLab-only on-policy replay contract. Fixed base LPS2 and fixed, observed
 * hereditary logit offsets. No NES rows, evolving adapters or imported
 * untrusted journals. A future local rollout producer must provide actual
 * observations, actions, rewards and death/truncation evidence.
 */
public final class BioLabPpoReplay {
 public static final String CONTRACT="BIOLAB_LPS2_FIXED_OFFSETS_V1";
 public static final int ACTIONS=6, MAX_STEPS=8192;
 private BioLabPpoReplay(){}

 public record Step(long tick,float[] observation,int legalMask,float[] offsets,
                    int action,double oldLogProb,float value,float reward){
  public Step{
   observation=copy(observation);offsets=copy(offsets);
  }
  @Override public float[] observation(){return copy(observation);}
  @Override public float[] offsets(){return copy(offsets);}
 }
 /** Consecutive decisions of exactly one cell. End is death or a
  * rollout truncation with the actual next observation, never a new cell. */
 public record Trajectory(long cellId,List<Step> steps,boolean terminal,
                         float[] bootstrapObservation,int bootstrapMask,float[] bootstrapOffsets){
  public Trajectory{
   steps=List.copyOf(steps);bootstrapObservation=copy(bootstrapObservation);
   bootstrapOffsets=copy(bootstrapOffsets);
  }
  @Override public float[] bootstrapObservation(){return copy(bootstrapObservation);}
  @Override public float[] bootstrapOffsets(){return copy(bootstrapOffsets);}
 }
 public record Batch(String contract,String policySha,List<Trajectory> trajectories){
  public Batch{trajectories=List.copyOf(trajectories);}
 }
 static record Prepared(List<Step> steps,PpoGaeTrainer.Targets targets){}

 private static float[] copy(float[] a){return a==null?null:a.clone();}
 private static void require(boolean ok,String message){
  if(!ok)throw new IllegalArgumentException("BIOLAB_PPO_BLOCKED: "+message);
 }
 private static void observation(float[] a){
  require(a!=null&&a.length==StudentPolicyNet.INPUT,"obs64");
  for(int i=0;i<a.length;i++){
   float v=a[i];
   require(Float.isFinite(v),"observation finite");
   if(i>=6)require(v==0,"reserved features must be zero");
   else{
    int bins=(i==2||i==3)?4:3;
    require(v>=0&&v<=1&&Math.abs(v*bins-Math.round(v*bins))<1e-5,"quantized observation");
   }
  }
 }
 private static void actionContext(int mask,float[] offsets){
  require(mask>0&&mask<=63,"legal mask");
  require(offsets!=null&&offsets.length==ACTIONS,"offset shape");
  for(float v:offsets)require(Float.isFinite(v)&&Math.abs(v)<=3,"offset range");
 }
 /** Same native hidden layers; actual genetic offsets are added to
  * the actor's raw logits before the masked softmax, not after it.
  * No change to StudentPolicyNet.forward or NES behavior. */
 public static StudentPolicyNet.Forward forward(StudentPolicyNet model,float[] obs,int mask,float[] offsets){
  require(model!=null&&model.actionCount==ACTIONS,"six-action policy");
  observation(obs);actionContext(mask,offsets);
  StudentPolicyNet.Forward base=model.forward(obs,mask);
  float[] hidden=base.h2();
  double[] score=new double[ACTIONS];
  double max=Double.NEGATIVE_INFINITY;
  for(int a=0;a<ACTIONS;a++){
   if((mask&(1<<a))==0){score[a]=Double.NEGATIVE_INFINITY;continue;}
   float z=model.ba[a];
   for(int j=0;j<StudentPolicyNet.HIDDEN;j++)z+=model.wa[a*StudentPolicyNet.HIDDEN+j]*hidden[j];
   require(Float.isFinite(z),"actor logit");
   score[a]=(double)z+offsets[a];
   max=Math.max(max,score[a]);
  }
  double total=0;
  for(int a=0;a<ACTIONS;a++){score[a]=Math.exp(score[a]-max);total+=score[a];}
  require(Double.isFinite(total)&&total>0,"softmax");
  float[] p=new float[ACTIONS];
  for(int a=0;a<ACTIONS;a++)p[a]=(float)(score[a]/total);
  return new StudentPolicyNet.Forward(base.h1(),hidden,p,base.value());
 }
 static Prepared prepare(StudentPolicyNet base,Batch batch,PpoGaeTrainer.Config cfg){
  require(base!=null&&base.actionCount==ACTIONS&&cfg!=null&&batch!=null,"model/config/batch");
  require(CONTRACT.equals(batch.contract())&&base.sha256().equals(batch.policySha()),"policy provenance");
  require(!batch.trajectories().isEmpty()&&batch.trajectories().size()<=MAX_STEPS,"trajectory count");
  int total=0;
  Set<Long> ids=new HashSet<>();
  for(Trajectory tr:batch.trajectories()){
   require(tr.cellId()>0&&ids.add(tr.cellId()),"duplicate/invalid cell id");
   require(!tr.steps().isEmpty()&&tr.steps().size()<=MAX_STEPS-total,"step limit");
   total+=tr.steps().size();
  }
  require(total>=2,"at least two decisions");
  List<Step> flat=new ArrayList<>(total);
  float[] advantages=new float[total],normalized=new float[total],targets=new float[total];
  int pos=0;
  for(Trajectory tr:batch.trajectories()){
   List<Step> path=tr.steps();
   double bootstrap;
   if(tr.terminal()){
    require(tr.bootstrapObservation==null&&tr.bootstrapOffsets==null&&tr.bootstrapMask()==0,"terminal cannot bootstrap");
    bootstrap=0;
   }else{
    bootstrap=forward(base,tr.bootstrapObservation,tr.bootstrapMask(),tr.bootstrapOffsets).value();
   }
   long previous=-1;
   for(Step row:path){
    require(row.tick()>=0&&row.tick()<Long.MAX_VALUE&&(previous<0||row.tick()==previous+1),"nonconsecutive cell trajectory");
    previous=row.tick();
    require(row.action()>=0&&row.action()<ACTIONS&&(row.legalMask()&(1<<row.action()))!=0,"illegal action");
    require(Double.isFinite(row.oldLogProb())&&row.oldLogProb()<=0&&Float.isFinite(row.value())&&
      Float.isFinite(row.reward())&&Math.abs(row.reward())<=1,"finite bounded reward and behavior");
    StudentPolicyNet.Forward fp=forward(base,row.observation,row.legalMask(),row.offsets);
    float p=fp.probs()[row.action()];
    require(p>0&&Math.abs(Math.log(p)-row.oldLogProb())<=3e-5,"actual masked behavior probability");
    require(Math.abs(fp.value()-row.value())<=2e-6*(1+Math.abs(fp.value())),"critic estimate mismatch");
    flat.add(row);
   }
   double gae=0,next=bootstrap;
   for(int j=path.size()-1;j>=0;j--){
    Step row=path.get(j);
    gae=row.reward()+cfg.gamma()*next-row.value()+cfg.gamma()*cfg.lambda()*gae;
    require(Double.isFinite(gae)&&Math.abs(gae)<1e6,"GAE range");
    advantages[pos+j]=(float)gae;targets[pos+j]=(float)(gae+row.value());
    next=row.value();
   }
   pos+=path.size();
  }
  double mean=0;
  for(float a:advantages)mean+=a;
  mean/=total;
  double variance=0;
  for(float a:advantages)variance+=(a-mean)*(a-mean);
  double scale=Math.sqrt(variance/total+1e-8);
  for(int i=0;i<total;i++)normalized[i]=(float)((advantages[i]-mean)/scale);
  return new Prepared(List.copyOf(flat),new PpoGaeTrainer.Targets(advantages,normalized,targets));
 }
 public static PpoGaeTrainer.Targets computeTargets(StudentPolicyNet base,Batch batch,PpoGaeTrainer.Config cfg){
  return prepare(base,batch,cfg).targets();
 }
}
