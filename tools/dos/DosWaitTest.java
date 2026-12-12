package org.localpilot.android;
public class DosWaitTest {
    public static void main(String[] args){
        DosWait q=new DosWait();
        q.begin(0,1);
        assert q.poll(0,1,true,true)==DosWait.Step.WAIT;
        assert q.poll(100,1,true,false)==DosWait.Step.RUN;
        q.clear();
        assert q.poll(200,1,true,false)==DosWait.Step.IDLE;
        q.begin(0,1);
        q.begin(14000,1);
        assert q.poll(15000,1,true,false)==DosWait.Step.EXPIRED;
        q.begin(0,1);
        assert q.poll(1,2,true,false)==DosWait.Step.STOPPED;
        q.begin(0,2);
        assert q.poll(1,2,false,true)==DosWait.Step.STOPPED;
        q.begin(0,3);
        q.clear();
        assert q.poll(1,3,true,false)==DosWait.Step.IDLE;
        System.out.println("DOS wait OK");
    }
}
