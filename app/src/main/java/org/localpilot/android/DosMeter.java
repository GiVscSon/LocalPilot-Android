package org.localpilot.android;

import java.util.Locale;

/** One window contains exactly 500 ms of mono PCM at 48 kHz. */
final class DosMeter {
    private int count, windows, quiet;
    private double sum;
    String label;
    String json;

    void accept(short[] pcm, int length) {
        if (length < 0 || length > pcm.length) throw new IllegalArgumentException();
        for (int i=0; i<length; i++) {
            double sample=pcm[i]/32768.0;
            sum+=sample*sample;
            if (++count != 24000) continue;
            double level=10*Math.log10(Math.max(1e-12,sum/count));
            windows++;
            quiet=level > -65 ? 0 : quiet+1;
            label=String.format(Locale.ROOT,"%.1f dBFS · %.1f с · %s",level,windows*.5,
                quiet==0 ? "Есть сигнал" : quiet<6 ? "Тихо" : "Тишина · проверьте эфир и разрешения");
            json=String.format(Locale.ROOT,
                "{\"schema\":\"localpilot-telemetry-v1\",\"rms_dbfs\":%.1f,\"quiet_ms\":%d,\"window_ms\":500}",
                level,quiet*500L);
            count=0;
            sum=0;
        }
    }
}
