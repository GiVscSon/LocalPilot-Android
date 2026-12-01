package org.localpilot.shared;

import java.util.List;
import java.util.UUID;

/** Process-wide coordinator for bounded research runs. Not an input authority.
 * The host drives real engines; phases may advance only with the owning lease.
 * Candidate evaluation is diagnostic, never permission to activate weights.
 */
public final class ResearchCoordinator {
 public enum Phase { CONNECT, COLLECT, TRAIN, EVALUATE, COMPLETE, CANCELLED }
 public record Lease(String id,String environment){}
 public record Snapshot(String id,String environment,Phase phase){}
 public record Arm(long popTicks,long stressPopTicks,int finalPopulation,double effectiveRoots){
  public Arm{
   if(popTicks<=0||stressPopTicks<0||stressPopTicks>popTicks||
      finalPopulation<0||!Double.isFinite(effectiveRoots)||effectiveRoots<0)
    throw new IllegalArgumentException("Invalid measured ecology");
  }
 }
 public record Pair(String seed,Arm baseline,Arm candidate){
  public Pair{
   if(seed==null||seed.isBlank()||baseline==null||candidate==null)
    throw new IllegalArgumentException("Invalid pair");
  }
 }
 public record Verdict(boolean diagnosticPass,String reason,boolean autoActivate){
  public Verdict{if(autoActivate)throw new IllegalArgumentException("Automatic activation prohibited");}
 }
 private static final ResearchCoordinator PROCESS=new ResearchCoordinator();
 public static ResearchCoordinator process(){return PROCESS;}
 private Lease owner;
 private Phase phase;
 public synchronized Lease beginBioLab(){
  if(owner!=null)return null;
  owner=new Lease(UUID.randomUUID().toString(),"BIOLAB_FIXED_LPS2");phase=Phase.CONNECT;return owner;
 }
 public synchronized boolean owns(Lease lease){return lease!=null&&lease==owner;}
 public synchronized boolean advance(Lease lease,Phase next){
  if(!owns(lease)||next==null)return false;
  boolean legal=(phase==Phase.CONNECT&&next==Phase.COLLECT)||
    (phase==Phase.COLLECT&&next==Phase.TRAIN)||(phase==Phase.TRAIN&&next==Phase.EVALUATE);
  if(legal)phase=next;return legal;
 }
 public synchronized Snapshot snapshot(){return owner==null?new Snapshot("","",phase):new Snapshot(owner.id(),owner.environment(),phase);}
 public synchronized boolean complete(Lease lease){
  if(!owns(lease)||phase!=Phase.EVALUATE)return false;
  phase=Phase.COMPLETE;owner=null;return true;
 }
 public synchronized boolean cancel(Lease lease){
  if(!owns(lease))return false;
  phase=Phase.CANCELLED;owner=null;return true;
 }
 public static final int TEST_SEEDS=2,TEST_TICKS=400;
 public static Verdict evaluate(List<Pair> pairs){
  if(pairs==null||pairs.size()!=TEST_SEEDS||pairs.get(0).seed().equals(pairs.get(1).seed()))
   throw new IllegalArgumentException("Require two different paired worlds");
  for(Pair p:pairs){
   Arm b=p.baseline(),c=p.candidate();
   if(b.stressPopTicks()==0||b.finalPopulation()==0||b.effectiveRoots()==0)
    return new Verdict(false,"BASELINE_DEGENERATE",false);
   if(c.popTicks()<1.05*b.popTicks()||c.stressPopTicks()<b.stressPopTicks()||
      c.finalPopulation()<.90*b.finalPopulation()||c.effectiveRoots()<.90*b.effectiveRoots())
    return new Verdict(false,"ECOLOGY_GATE_NOT_MET",false);
  }
  return new Verdict(true,"DIAGNOSTIC_GATE_MET_NOT_PROMOTION",false);
 }
}
