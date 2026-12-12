package org.localpilot.android;

final class DosSpeech implements AutoCloseable {
    DosSpeech(android.content.Context context){}
    void offer(short[] frame,int n){}
    String caption(){return "Русские субтитры доступны в сборке DOS Speech";}
    boolean speaking(){return false;}
    java.util.List<DosReply.Utterance> drainFinals(){return java.util.Collections.emptyList();}
    String phrase(){return "";}
    public void close(){}
}
