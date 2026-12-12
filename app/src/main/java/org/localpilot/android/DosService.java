package org.localpilot.android;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DosService extends Service {
    static volatile String status="Готов к запуску", counters;
    static volatile boolean running;
    static volatile long session;
    static volatile DosSpeech speech;
    private final AtomicBoolean live=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioRecord record;
    private static final String CHANNEL="dos_meter";

    private Notification notice(String label) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,DosActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,0,new Intent(this,DosService.class)
            .setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("DOS LIVE · Twitch").setContentText(label).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Стоп",stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if(intent==null || "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if(running) return START_NOT_STICKY;
        session++;
        running=true;
        live.set(true);
        counters=null;
        status="Подключение";
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"DOS LIVE",NotificationManager.IMPORTANCE_LOW));
            startForeground(7812,notice(status),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            int uid=getPackageManager().getApplicationInfo("tv.twitch.android.app",0).uid;
            Intent grant=intent.getParcelableExtra("grant");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,grant);
            if(projection==null) throw new IllegalStateException("Нет разрешения на захват");
            projection.registerCallback(new MediaProjection.Callback(){
                @Override public void onStop(){ if(live.get()) stopSelf(); }
            },main);
            AudioPlaybackCaptureConfiguration config=new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUid(uid).addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
            int min=AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0) throw new IllegalStateException("48 кГц недоступны");
            record=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min,9600)).build();
            record.startRecording();
            if(record.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Захват не запущен");
            if(intent.getBooleanExtra("speech",false)) speech=new DosSpeech(this);
            new Thread(this::read,"dos-meter").start();
            workerStarted=true;
        } catch(Exception error){ fail(error); }
        return START_NOT_STICKY;
    }

    private void fail(Exception error) {
        status="Ошибка · "+error;
        stopSelf();
    }

    private void read() {
        DosMeter meter=new DosMeter();
        short[] pcm=new short[960];
        try {
            while(live.get()){
                int n=record.read(pcm,0,pcm.length,AudioRecord.READ_BLOCKING);
                if(n<=0) throw new IllegalStateException("AudioRecord "+n);
                DosSpeech current=speech;
                if(current!=null && live.get()) current.offer(pcm,n);
                String previous=meter.json;
                meter.accept(pcm,n);
                if(previous==meter.json) continue;
                String label=meter.label, data=meter.json;
                main.post(()->{
                    if(!live.get()) return;
                    counters=data;
                    status=label;
                    try { getSystemService(NotificationManager.class).notify(7812,notice(label)); }
                    catch(SecurityException ignored) {}
                });
            }
        } catch(Exception error){ main.post(()->{ if(live.get()) fail(error); }); }
        finally { synchronized(this){ record.release(); record=null; } }
    }

    @Override public synchronized void onDestroy(){
        live.set(false);
        if(speech!=null) speech.close();
        speech=null;
        if(record!=null){
            try { record.stop(); } catch(IllegalStateException ignored) {}
            if(!workerStarted) record.release();
        }
        if(projection!=null) projection.stop();
        counters=null;
        running=false;
        if(!status.startsWith("Ошибка")) status="Остановлено";
        super.onDestroy();
    }
    private boolean workerStarted;
    @Override public IBinder onBind(Intent intent){return null;}
}
