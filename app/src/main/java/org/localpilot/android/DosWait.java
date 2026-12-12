package org.localpilot.android;

/** Main-thread only. One request, tied to the capture session that created it. */
final class DosWait {
    enum Step { IDLE, WAIT, RUN, EXPIRED, STOPPED }
    private long deadline, session;
    private boolean pending;
    void begin(long now,long currentSession){
        if(pending) return;
        session=currentSession;
        deadline=now+15000;
        pending=true;
    }
    void clear(){pending=false;}
    boolean pending(){return pending;}
    Step poll(long now,long currentSession,boolean capturing,boolean busy){
        if(!pending) return Step.IDLE;
        if(!capturing || currentSession!=session){clear();return Step.STOPPED;}
        if(now>=deadline){clear();return Step.EXPIRED;}
        return busy?Step.WAIT:Step.RUN;
    }
}
