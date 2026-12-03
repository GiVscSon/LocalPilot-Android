package org.localpilot.shared;

/** Pure JVM boundary tests. No NES is run, no actions or rewards are claimed. */
public final class FastMotorContractTest {
 private static final String ROM=VoidLancerGameState.ROM_SHA;
 private static final String SHA="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
 private static final String OTHER_SHA="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
 private static final VoidLancerGameState GAME=
   new VoidLancerGameState(1,120,200,3,3,1,0,0,0,0);
 private static int checks;

 private static FastMotorContract.Proposal p(FastMotorContract.Source source,String action,int frames) {
  return new FastMotorContract.Proposal(ROM,"123",100,456,7,1000,
    source,source==FastMotorContract.Source.STUDENT_POLICY?SHA:"",action,frames);
 }
 private static FastMotorContract.Current c(boolean enabled,boolean stopped,boolean free,
    boolean heuristicOptIn,boolean evaluation,VoidLancerGameState state) {
  return new FastMotorContract.Current(ROM,"123",100,456,7,
    enabled,stopped,free,heuristicOptIn,SHA,evaluation,state);
 }
 private static FastMotorContract.Current good(){
  return c(true,false,true,true,false,GAME);
 }
 private static void expect(FastMotorContract.Verdict expected,FastMotorContract.Proposal p,
    FastMotorContract.Current c,long now){
  FastMotorContract.Verdict actual=FastMotorContract.inspect(p,c,now);
  if(actual!=expected)throw new AssertionError("expected "+expected+" got "+actual);
  checks++;
 }

 private static void require(boolean valid,String message){
  if(!valid)throw new AssertionError(message);
  checks++;
 }
 private static FastMotorContract.Current context(HarnessCoordinator.Snapshot s,boolean stopPending){
  return new FastMotorContract.Current(ROM,s.epoch(),100,456,s.stopRevision(),true,stopPending,
    !s.waiting()&&!s.actionInFlight(),true,null,false,GAME);
 }

 public static void main(String[] ignored) {
  var h=FastMotorContract.Source.EXPLICIT_ROM_HEURISTIC;
  var s=FastMotorContract.Source.STUDENT_POLICY;
  var base=p(h,"RIGHT+A",4);
  expect(FastMotorContract.Verdict.ADMISSIBLE,base,good(),1070);
  expect(FastMotorContract.Verdict.ADMISSIBLE,p(h,"A",8),good(),1000);
  expect(FastMotorContract.Verdict.ADMISSIBLE,p(s,"LEFT",16),
    c(true,false,true,false,true,GAME),1050);
  expect(FastMotorContract.Verdict.MISSING_DATA,null,good(),1050);
  expect(FastMotorContract.Verdict.MISSING_DATA,base,null,1050);
  expect(FastMotorContract.Verdict.DISABLED,base,c(false,false,true,true,false,GAME),1050);
  expect(FastMotorContract.Verdict.STOPPED,base,c(true,true,true,true,false,GAME),1050);
  expect(FastMotorContract.Verdict.INPUT_BUSY,base,c(true,false,false,true,false,GAME),1050);
  expect(FastMotorContract.Verdict.DISABLED,base,c(true,false,true,false,false,GAME),1050);
  expect(FastMotorContract.Verdict.ROM_UNTRUSTED,
    new FastMotorContract.Proposal(OTHER_SHA,"123",100,456,7,1000,h,"","A",4),good(),1050);
  expect(FastMotorContract.Verdict.EPOCH_MISMATCH,
    new FastMotorContract.Proposal(ROM,"124",100,456,7,1000,h,"","A",4),good(),1050);
  expect(FastMotorContract.Verdict.STALE_OBSERVATION,
    new FastMotorContract.Proposal(ROM,"123",99,456,7,1000,h,"","A",4),good(),1050);
  expect(FastMotorContract.Verdict.STALE_OBSERVATION,
    new FastMotorContract.Proposal(ROM,"123",100,457,7,1000,h,"","A",4),good(),1050);
  expect(FastMotorContract.Verdict.STALE_OBSERVATION,base,good(),1251);
  expect(FastMotorContract.Verdict.STALE_OBSERVATION,base,good(),999);
  expect(FastMotorContract.Verdict.STOP_REVISION_MISMATCH,
    new FastMotorContract.Proposal(ROM,"123",100,456,8,1000,h,"","A",4),good(),1050);
  expect(FastMotorContract.Verdict.PHASE_MISMATCH,base,
    c(true,false,true,true,false,new VoidLancerGameState(0,0,0,0,0,0,0,0,0,0)),1050);
  expect(FastMotorContract.Verdict.ILLEGAL_BUTTON,p(h,"START",4),good(),1050);
  expect(FastMotorContract.Verdict.ILLEGAL_BUTTON,p(h,"WAIT",4),good(),1050);
  expect(FastMotorContract.Verdict.ILLEGAL_BUTTON,p(h,"UP+DOWN",4),good(),1050);
  expect(FastMotorContract.Verdict.ILLEGAL_BUTTON,p(h,"NONE",4),good(),1050);
  expect(FastMotorContract.Verdict.ILLEGAL_BUTTON,p(h,"B",4),
    c(true,false,true,true,false,new VoidLancerGameState(1,120,200,3,0,1,0,0,0,0)),1050);
  expect(FastMotorContract.Verdict.INVALID_DURATION,p(h,"A",32),good(),1050);
  expect(FastMotorContract.Verdict.POLICY_UNAPPROVED,p(s,"A",4),good(),1050);
  expect(FastMotorContract.Verdict.POLICY_IDENTITY_MISMATCH,
    new FastMotorContract.Proposal(ROM,"123",100,456,7,1000,s,OTHER_SHA,"A",4),
    c(true,false,true,true,true,GAME),1050);
  expect(FastMotorContract.Verdict.POLICY_IDENTITY_MISMATCH,
    new FastMotorContract.Proposal(ROM,"123",100,456,7,1000,h,SHA,"A",4),good(),1050);
  // Observe the current coordinator read-only, not a second input owner.
  var existing=new HarnessCoordinator();
  existing.reset("123",HarnessCoordinator.Mode.REALTIME_MODE);
  var idle=existing.snapshot();
  var live=new FastMotorContract.Proposal(ROM,idle.epoch(),100,456,idle.stopRevision(),1000,h,"","RIGHT+A",4);
  expect(FastMotorContract.Verdict.ADMISSIBLE,live,context(idle,false),1050);
  if(existing.snapshot().actionInFlight())throw new AssertionError("Admission must not issue input");
  if(existing.start(HarnessCoordinator.Actor.HEURISTIC,idle.epoch(),"RIGHT+A",100,456,4,1050)!=null)
   throw new AssertionError("Public chord authority must not expand without explicit integration");
  if(existing.start(HarnessCoordinator.Actor.MANUAL,idle.epoch(),"LEFT",100,456,0,1051)==null)
   throw new AssertionError("Ordinary manual owner must remain available");
  expect(FastMotorContract.Verdict.INPUT_BUSY,live,context(existing.snapshot(),false),1052);
  long stopped=existing.requestStop(idle.epoch(),"USER_STOP");
  expect(FastMotorContract.Verdict.STOPPED,live,context(existing.snapshot(),true),1053);
  if(!existing.confirmStop(idle.epoch(),stopped))throw new AssertionError("Existing STOP was not confirmed");
  expect(FastMotorContract.Verdict.STOP_REVISION_MISMATCH,live,context(existing.snapshot(),false),1054);
  existing.reset("124",HarnessCoordinator.Mode.STEP_MODE);
  expect(FastMotorContract.Verdict.EPOCH_MISMATCH,live,context(existing.snapshot(),false),1055);
  // The actual coordinator accepts a chord only through a dedicated fast ticket.
  var slow=existing.beginGame("124",200,654,2000);
  var chord=new FastMotorContract.Proposal(ROM,"124",200,654,existing.stopRevision(),2000,h,"","RIGHT+A",4);
  require(existing.admitFastMotorStep(slow,chord,ROM,GAME,200,654,2001)==null,
    "The fast port cannot consume an async ModelLab ticket");
  require(existing.awaiting(slow),"Failing admission must not cancel the slow ticket");
  existing.stop();
  long rev=existing.stopRevision();
  var fast=existing.beginFastMotorStep("124",ROM,true,200,654,2010);
  chord=new FastMotorContract.Proposal(ROM,"124",200,654,rev,2010,h,"","RIGHT+A",4);
  require(!existing.consume(fast.nonce,"124",200,654,2011),"ModelLab cannot consume a fast ticket");
  require(existing.start(HarnessCoordinator.Actor.FAST_MOTOR,"124","RIGHT+A",200,654,4,2011)==null,
    "Generic start cannot mint a fast permit");
  var permit=existing.admitFastMotorStep(fast,chord,ROM,GAME,200,654,2011);
  require(permit!=null&&permit.actor==HarnessCoordinator.Actor.FAST_MOTOR&&"RIGHT+A".equals(permit.button),
    "Dedicated fresh ticket admits the tested chord");
  require(existing.admitFastMotorStep(fast,chord,ROM,GAME,200,654,2012)==null,"Ticket cannot be reused");
  require(existing.authorizesStep("124",permit.nonce,4,2012),"Current WebView step fence sees matching permit");
  require(!existing.authorizesStep("124",permit.nonce,8,2012),"Wrong frame budget refused");
  require(!existing.authorizesStep("124",permit.nonce,4,2262),"Expired fast permit refused");
  long stoppedFast=existing.requestStop("124","USER_STOP");
  require(!existing.authorizesStep("124",permit.nonce,4,2013),"STOP revokes fast permit immediately");
  require(!existing.complete(permit,"124",204,655,true,true,2013),"Late callback cannot complete after STOP");
  require(existing.confirmStop("124",stoppedFast),"Existing STOP acknowledgement retained");
  var retired=existing.beginFastMotorStep("124",ROM,true,220,655,2400);
  var late=new FastMotorContract.Proposal(ROM,"124",220,655,existing.stopRevision(),2400,h,"","RIGHT+A",4);
  require(existing.admitFastMotorStep(retired,late,ROM,GAME,220,655,2651)==null,"Freshness comes from actual ticket age");
  require(!existing.awaiting(retired),"Rejected proposal releases its own slot");
  var retry=existing.beginFastMotorStep("124",ROM,true,220,655,2652);
  var ok=new FastMotorContract.Proposal(ROM,"124",220,655,existing.stopRevision(),2652,h,"","RIGHT+A",4);
  var retried=existing.admitFastMotorStep(retry,ok,ROM,GAME,220,655,2653);
  require(retried!=null&&existing.complete(retried,"124",224,656,true,true,2654),
    "Existing permit completion accepts exact frame and ACK, not reward");
  existing.reset("125",HarnessCoordinator.Mode.REALTIME_MODE);
  try{
   existing.beginFastMotorStep("125",ROM,true,300,655,2800);
   throw new AssertionError("This test seam must not enable real-time fast input");
  }catch(IllegalStateException expected){checks++;}
  System.out.println("FAST_MOTOR_CONTRACT_HOST_PASS checks="+checks+
    " synthetic_contract_only=true gameEvidence=false");
 }
}
