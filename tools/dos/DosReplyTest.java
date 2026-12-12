package org.localpilot.android;

public class DosReplyTest {
 private static void eq(boolean value,String message){
  if(!value)throw new AssertionError(message);
 }
 private static void say(DosReply r,long id,String text,long now){r.observe(new DosReply.Utterance(id,text),now);}
 public static void main(String[] args){
  DosReply r=new DosReply();
  String first="как же мы выиграли", answer="Что решило исход боя?";
  say(r,1,"ну",0);
  eq(r.begin(0,true)==null,"short only in context");
  say(r,2,first,100);
  eq(r.begin(100,false)==null,"busy does not consume");
  DosReply.Turn t=r.begin(101,true);
  eq(t!=null&&t.phrase.equals(first)&&t.context.contains("Стример: ну"),"first and history");
  for(int i=3;i<=6;i++){
   say(r,i,"следующая реплика номер "+i,101+i);
   eq(r.begin(101+i,true)==null,"one in flight");
  }
  r.complete(t,answer,500);
  eq(r.poll(501,true,true)==null,"does not talk over streamer");
  eq(r.poll(502,false,false)==null,"waits for TTS");
  DosReply.Line l=r.poll(503,false,true);
  eq(l!=null&&l.model&&l.text.equals(answer),"new phrases did not drop response");
  r.delivered(l,false,503);
  DosReply.Turn newest=r.begin(504,true);
  eq(newest!=null&&newest.phrase.endsWith("6"),"TTS failure does not throttle latest");
  r.complete(newest,"Что меняет этот выбор?",505);
  DosReply.Line second=r.poll(506,false,true);
  eq(second!=null,"second reply ready");
  r.delivered(second,true,506);
  say(r,7,"держим следующий рубеж",18000);
  eq(r.begin(18505,true)==null,"cooldown only after queue success");
  DosReply.Turn after=r.begin(18506,true);
  eq(after!=null&&after.context.contains("Соведущий: "+second.text),"reply memory");
  r.complete(after,"Что меняет этот выбор?",18507);
  eq(r.poll(18508,false,true)==null,"no repeat");
  say(r,8,"пытаемся собрать больше ресурсов",18510);
  DosReply.Turn fallbackTurn=r.begin(18510,true);
  r.retry(fallbackTurn);
  DosReply.Turn retry=r.begin(18511,true);
  eq(retry!=null&&retry.phrase.equals(fallbackTurn.phrase),"busy rollback");
  r.complete(retry,"bad",18512);
  DosReply.Line fallback=r.poll(18513,false,true);
  eq(fallback!=null&&!fallback.model&&fallback.text.equals("На что лучше потратить запас?"),"template identified");
  eq(r.poll(30511,false,true)==null,"unspoken reply expires");
  say(r,9,"дослушаем длинную реплику",30520);
  DosReply.Turn stale=r.begin(30520,true);
  r.complete(stale,answer,42520);
  eq(r.poll(42521,false,true)==null,"late inference result rejected");
  for(int i=10;i<40;i++)say(r,i,"это отдельная сравнительная реплика номер "+i,43000+i);
  eq(r.historySize()==20,"bounded memory");
  say(r,39,"эта доставка той же фразы уже учтена",43100);
  DosReply.Turn beforeStop=r.begin(43200,true);
  eq(beforeStop!=null&&beforeStop.phrase.endsWith("39")&&beforeStop.context.length()<=800,"bounded prompt and event id");
  r.clear();
  r.complete(beforeStop,answer,43201);
  eq(r.historySize()==0&&r.poll(43201,false,true)==null,"stop clears memory and bars late response");
  eq(!DosReply.russian("How are you?",first),"language filter");
  eq(!DosReply.russian("Как же мы выиграли?",first),"quote filter");
  eq(!DosReply.russian("А а а?",first),"repetition filter");
  eq(!DosReply.russian("Следовательно, сейчас начнётся атака?","сейчас начнётся атака"),"echo filter");
  eq(DosReply.russian(answer,first),"model filter");
  System.out.println("DOS reply: 24 checks passed");
 }
}
