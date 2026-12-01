import java.util.List;
import org.localpilot.shared.ResearchCoordinator;
public class ResearchCoordinatorVerify {
 public static void main(String[] args)throws Exception{
  var r=ResearchCoordinator.process();
  var a=r.beginBioLab();
  if(a==null||r.beginBioLab()!=null||r.advance(a,ResearchCoordinator.Phase.TRAIN))
   throw new AssertionError("ownership/order");
  if(!r.advance(a,ResearchCoordinator.Phase.COLLECT)||!r.advance(a,ResearchCoordinator.Phase.TRAIN)||
     !r.advance(a,ResearchCoordinator.Phase.EVALUATE)||!r.cancel(a))
   throw new AssertionError("phase/STOP");
  var b=r.beginBioLab();
  if(b==null||r.cancel(a)||r.complete(a)||r.advance(a,ResearchCoordinator.Phase.COLLECT))
   throw new AssertionError("stale callback");
  if(r.complete(b)||!r.advance(b,ResearchCoordinator.Phase.COLLECT)||
     !r.advance(b,ResearchCoordinator.Phase.TRAIN)||!r.advance(b,ResearchCoordinator.Phase.EVALUATE)||!r.complete(b))
   throw new AssertionError("completion");
  var base=new ResearchCoordinator.Arm(10000,4000,100,20);
  var same=new ResearchCoordinator.Pair("seed1",base,base);
  var better=new ResearchCoordinator.Arm(10600,4100,100,20);
  var p=new ResearchCoordinator.Pair("seed1",base,better);
  var q=new ResearchCoordinator.Pair("seed2",base,better);
  var good=ResearchCoordinator.evaluate(List.of(p,q));
  if(!good.diagnosticPass()||good.autoActivate()||
     ResearchCoordinator.evaluate(List.of(same,q)).diagnosticPass())
   throw new AssertionError("diagnostic gate");
  try{ResearchCoordinator.evaluate(List.of(p,p));throw new AssertionError("duplicate seeds");}
  catch(IllegalArgumentException expected){}
  String id="12345678-1234-1234-1234-123456789abc";
  var screen=List.of(new ResearchCoordinator.Pair(ResearchCoordinator.seed(id,false,0),base,better),
    new ResearchCoordinator.Pair(ResearchCoordinator.seed(id,false,1),base,better));
  var eight=new java.util.ArrayList<ResearchCoordinator.Pair>();
  for(int i=0;i<8;i++)eight.add(new ResearchCoordinator.Pair(ResearchCoordinator.seed(id,true,i),base,better));
  var extended=ResearchCoordinator.evaluateHeldout(id,screen,eight);
  if(!extended.passed()||extended.autoActivate()||extended.positivePairs()!=8||Math.abs(extended.meanPopulationGain()-.06)>1e-9)throw new AssertionError("held-out gate");
  var duplicate=new java.util.ArrayList<>(eight);duplicate.set(0,eight.get(1));
  try{ResearchCoordinator.evaluateHeldout(id,screen,duplicate);throw new AssertionError("duplicate held-out");}catch(IllegalArgumentException expected){}
  var overlap=new java.util.ArrayList<>(eight);overlap.set(0,screen.get(0));
  try{ResearchCoordinator.evaluateHeldout(id,screen,overlap);throw new AssertionError("screen reused");}catch(IllegalArgumentException expected){}
  var bad=new java.util.ArrayList<>(eight);bad.set(0,new ResearchCoordinator.Pair(ResearchCoordinator.seed(id,true,0),base,new ResearchCoordinator.Arm(8000,4000,100,20)));
  if(ResearchCoordinator.evaluateHeldout(id,screen,bad).passed())throw new AssertionError("harm passed");
  var tied=new java.util.ArrayList<>(eight);for(int i=0;i<2;i++)tied.set(i,new ResearchCoordinator.Pair(ResearchCoordinator.seed(id,true,i),base,base));
  if(ResearchCoordinator.evaluateHeldout(id,screen,tied).passed())throw new AssertionError("six positive passed");
  for(var phase:List.of(ResearchCoordinator.Phase.CONNECT,ResearchCoordinator.Phase.COLLECT,ResearchCoordinator.Phase.TRAIN,ResearchCoordinator.Phase.EVALUATE)){
   var lease=r.beginBioLab();for(var next:List.of(ResearchCoordinator.Phase.COLLECT,ResearchCoordinator.Phase.TRAIN,ResearchCoordinator.Phase.EVALUATE)){
    if(r.snapshot().phase()==phase)break;
    if(!r.advance(lease,next))throw new AssertionError("phase sequence");
   }
   if(!r.cancel(lease)||r.completeAndPublish(lease,()->false,()->{throw new AssertionError("cancelled published");}))throw new AssertionError("STOP at "+phase);
  }
  var lease=r.beginBioLab();r.advance(lease,ResearchCoordinator.Phase.COLLECT);r.advance(lease,ResearchCoordinator.Phase.TRAIN);r.advance(lease,ResearchCoordinator.Phase.EVALUATE);
  if(r.completeAndPublish(lease,()->true,()->{throw new AssertionError("revision cancelled published");}))throw new AssertionError("stale revision");
  try{r.completeAndPublish(lease,()->false,()->{throw new java.io.IOException("write failure");});throw new AssertionError("publication failure");}catch(java.io.IOException expected){}
  if(!r.owns(lease)||r.snapshot().phase()!=ResearchCoordinator.Phase.EVALUATE)throw new AssertionError("failed publication completed");
  var writes=new java.util.concurrent.atomic.AtomicInteger();
  if(!r.completeAndPublish(lease,()->false,()->writes.incrementAndGet())||writes.get()!=1||r.cancel(lease)||r.owns(lease))throw new AssertionError("publication ownership");
  System.out.println("RESEARCH_COORDINATOR_CONTRACT_PASS heldoutSeeds=8 stopAllPhases=true autoActivate=false");
 }
}
