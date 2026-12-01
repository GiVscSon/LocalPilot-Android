import java.util.List;
import org.localpilot.shared.ResearchCoordinator;
public class ResearchCoordinatorVerify {
 public static void main(String[] args){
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
  System.out.println("RESEARCH_COORDINATOR_CONTRACT_PASS");
 }
}
