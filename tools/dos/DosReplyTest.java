package org.localpilot.android;
public class DosReplyTest {
 public static void main(String[] args){
  DosReply r=new DosReply();
  String p="как же мы выиграли";
  assert !r.accept("ну",0);
  assert r.accept(p,1);
  assert !r.accept("второй вариант",18000);
  assert !r.accept(p,19000);
  assert r.accept("ещё один ход",19001);
  assert DosReply.fresh(0,11999,p,p);
  assert !DosReply.fresh(0,12000,p,p);
  assert !DosReply.fresh(0,1,p,"другая речь");
  assert !DosReply.russian("How are you?",p);
  assert !DosReply.russian("Как же мы выиграли?",p);
  assert !DosReply.russian("А а а?",p);
  assert !DosReply.russian("я вспоминал, что выигралы последний бой?",p);
  assert !DosReply.russian("Следовательно, сейчас начнётся атака?","сейчас начнётся атака");
  assert DosReply.russian("Что решило исход боя?",p);
  assert r.choose(p,"bad").equals("А какой момент решил исход?");
  assert r.choose(p,"bad").isEmpty();
  assert r.choose("вот это да","bad").isEmpty();
  assert r.choose(p,"Что решило исход боя?").equals("Что решило исход боя?");
  System.out.println("DOS reply OK");
 }
}
