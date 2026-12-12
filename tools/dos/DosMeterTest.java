package org.localpilot.android;

public class DosMeterTest {
    public static void main(String[] args) {
        DosMeter m=new DosMeter();
        short[] frame=new short[24000];
        m.accept(frame,23999);
        assert m.json==null;
        m.accept(frame,1);
        assert m.json.contains("-120.0");
        for(int i=0;i<5;i++) m.accept(frame,frame.length);
        assert m.json.contains("\"quiet_ms\":3000");
        java.util.Arrays.fill(frame,(short)-16384);
        m.accept(frame,frame.length);
        assert m.json.contains("-6.0");
        assert m.json.contains("\"quiet_ms\":0");
        LocalCoreContract.diagnostic(m.json);
        try { m.accept(frame,24001); throw new AssertionError(); }
        catch(IllegalArgumentException expected) {}
        System.out.println("DOS meter OK");
    }
}
