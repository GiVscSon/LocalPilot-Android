package org.localpilot.shared;

import java.io.IOException;
import java.nio.file.Path;
import static org.localpilot.shared.PpoGaeTrainer.*;

/** Biological replay admission with the existing shared PPO optimizer. */
public final class BioLabPpoTrainer {
 private BioLabPpoTrainer(){}
 /** BioLab-specific entry point. Reuses the existing Adam and backprop
  * implementation, but validates a separate biological replay contract.
  * Never writes active NES/ModelLab policies. Fixed offsets only. */
 public static Report updateBioLabCandidate(StudentPolicyNet active,
                    BioLabPpoReplay.Batch rollout,Path candidateWeights,
                    Config config)throws IOException {
  return updateBioLabCandidate(active,rollout,candidateWeights,config,()->false);
 }
 private static void checkStop(java.util.function.BooleanSupplier stop){
  if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())
   throw new IllegalStateException("BIOLAB_PPO_CANCELLED_STOP");
 }
 public static Report updateBioLabCandidate(StudentPolicyNet active,
                    BioLabPpoReplay.Batch rollout,Path candidateWeights,
                    Config config,java.util.function.BooleanSupplier stop)throws IOException {
  return updateCandidate(active,rollout,candidateWeights,config,stop,false);
 }
 // Only the verified frozen-adapter intake may select head-only optimization.
 static Report updateCandidate(StudentPolicyNet active,BioLabPpoReplay.Batch rollout,Path candidateWeights,
                    Config config,java.util.function.BooleanSupplier stop,boolean freezeHidden)throws IOException {
  if(stop==null)throw new IllegalArgumentException("Missing cancellation token");
  checkStop(stop);
  if(candidateWeights==null)throw new IllegalArgumentException("Missing candidate path");
  Path destination=candidateWeights.toAbsolutePath().normalize();
  Path parent=destination.getParent();
  Path models=parent==null?null:parent.getParent();
  Path lab=models==null?null:models.getParent();
  if(parent==null||models==null||lab==null||
     !"candidates".equals(parent.getFileName().toString())||
     !"models".equals(models.getFileName().toString())||
     !"biolab".equals(lab.getFileName().toString())||
     !destination.getFileName().toString().matches("biolab-[a-zA-Z0-9_-]+\\.lps2")||
     java.nio.file.Files.isSymbolicLink(lab)||
     java.nio.file.Files.isSymbolicLink(models)||
     java.nio.file.Files.isSymbolicLink(parent)||
     java.nio.file.Files.isSymbolicLink(destination))
   throw new IOException("BIOLAB_CANDIDATE_DESTINATION_REQUIRED");
  var batch=BioLabPpoReplay.prepare(active,rollout,config);
  checkStop(stop);
  var steps=batch.steps();
  float[] advantages=batch.targets().normalizedAdvantages(),targets=batch.targets().criticTargets();
  String before=active.sha256();
  StudentPolicyNet candidate=active.candidateCopy();
  Adam adam=new Adam(new Grad(candidate.actionCount).all());
  double policyLoss=0,valueLoss=0;
  float lastKl=0;
  int updates=0;
  boolean stoppedForKl=false;
  for(int epoch=0;epoch<config.epochs();epoch++){
   checkStop(stop);
   // A trial update is only accepted if its measured post-update KL is safe.
   StudentPolicyNet trial=candidate.candidateCopy();
   Grad gradients=new Grad(trial.actionCount);
   double epochPolicyLoss=0,epochValueLoss=0;
   for(int t=0;t<steps.size();t++){
    checkStop(stop);
    var row=steps.get(t);
    float[] obs=row.observation();
    var fp=BioLabPpoReplay.forward(trial,obs,row.legalMask(),row.offsets());
    float[] p=fp.probs();
    double logRatio=Math.log(p[row.action()])-row.oldLogProb();
    if(!Double.isFinite(logRatio)||Math.abs(logRatio)>20)
     throw new IllegalStateException("BIOLAB_PPO_RATIO_EXPLODED");
    double ratio=Math.exp(logRatio),advantage=advantages[t];
    epochPolicyLoss+=clippedLoss(ratio,advantage,config.clipEps());
    double scale=dClippedLossByRatio(ratio,advantage,config.clipEps())*ratio;
    double entropy=0;
    for(int a=0;a<p.length;a++)if((row.legalMask()&(1<<a))!=0)
     entropy-=p[a]*Math.log(Math.max(1e-12,p[a]));
    float[] dz=new float[p.length];
    for(int a=0;a<p.length;a++)if((row.legalMask()&(1<<a))!=0)
     dz[a]=(float)(scale*((a==row.action()?1:0)-p[a])+
      config.entropyCoef()*p[a]*(Math.log(Math.max(1e-12,p[a]))+entropy));
    float diff=fp.value()-targets[t];
    epochValueLoss+=.5*diff*diff;
    backprop(trial,obs,fp,dz,config.valueCoef()*diff,gradients);
   }
   if(freezeHidden){
    java.util.Arrays.fill(gradients.w1,0);java.util.Arrays.fill(gradients.b1,0);
    java.util.Arrays.fill(gradients.w2,0);java.util.Arrays.fill(gradients.b2,0);
   }
   adam.step(trial,gradients,config,steps.size());
   if(freezeHidden&&(!java.util.Arrays.equals(active.w1,trial.w1)||!java.util.Arrays.equals(active.b1,trial.b1)||
      !java.util.Arrays.equals(active.w2,trial.w2)||!java.util.Arrays.equals(active.b2,trial.b2)))
    throw new IllegalStateException("Frozen projection changed");
   trial.toBytes();
   double kl=0;
   for(var row:steps){
    checkStop(stop);
    float p=BioLabPpoReplay.forward(trial,row.observation(),row.legalMask(),row.offsets()).probs()[row.action()];
    double diff=Math.log(p)-row.oldLogProb();
    if(!Double.isFinite(diff)||Math.abs(diff)>20)
     throw new IllegalStateException("BIOLAB_PPO_KL_DIVERGED");
    kl+=Math.expm1(diff)-diff;
   }
   kl/=steps.size();
   if(!Double.isFinite(kl)||kl>config.targetKl()){
    stoppedForKl=true;break;
   }
   candidate=trial;
   lastKl=(float)kl;
   policyLoss+=epochPolicyLoss;valueLoss+=epochValueLoss;updates++;
  }
  String after=candidate.sha256();
  if(updates==0||before.equals(after))throw new IllegalStateException("BIOLAB_PPO_ZERO_CHANGE_OR_KL_REJECT");
  int changed=0;
  byte[] original=active.toBytes(),modified=candidate.toBytes();
  for(int i=20;i<original.length;i+=4){
   boolean different=false;
   for(int j=0;j<4;j++)if(original[i+j]!=modified[i+j])different=true;
   if(different)changed++;
  }
  checkStop(stop);
  candidate.saveAtomically(destination);
  if(!after.equals(StudentPolicyNet.load(destination).sha256())||!before.equals(active.sha256()))
   throw new IOException("BIOLAB_PPO_CANDIDATE_CHECKSUM_MISMATCH");
  return new Report(before,after,steps.size(),updates,changed,
   (float)(policyLoss/(steps.size()*updates)),(float)(valueLoss/(steps.size()*updates)),
   lastKl,stoppedForKl);
 }
}
