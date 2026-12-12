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
    static volatile String activeSource;
    private String sourceLabel="Медиазвук";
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
            .setContentTitle("DOS LIVE · "+sourceLabel).setContentText(label).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Стоп",stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if(intent==null || "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if(running) return START_NOT_STICKY;
        String source=intent.getStringExtra("source");
        if(source==null||source.isEmpty()){
            status="Выберите источник звука";
            stopSelf();
            return START_NOT_STICKY;
        }
        activeSource=source;
        session++;
        running=true;
        live.set(true);
        counters=null;
        status="Подключение";
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"DOS LIVE",NotificationManager.IMPORTANCE_LOW));
            startForeground(7812,notice(status),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            boolean all="*".equals(source);
            int uid=android.os.Process.myUid();
            if(all) sourceLabel="Все доступные медиа";
            else {
                android.content.pm.ApplicationInfo app=getPackageManager().getApplicationInfo(source,0);
                if(app.uid==uid) throw new IllegalArgumentException("Выберите другое приложение");
                uid=app.uid;
                sourceLabel=app.loadLabel(getPackageManager()).toString();
            }
            Intent grant=intent.getParcelableExtra("grant");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,grant);
            if(projection==null) throw new IllegalStateException("Нет разрешения на захват");
            projection.registerCallback(new MediaProjection.Callback(){
                @Override public void onStop(){ if(live.get()) stopSelf(); }
            },main);
            AudioPlaybackCaptureConfiguration.Builder filter=new AudioPlaybackCaptureConfiguration.Builder(projection);
            if(all) filter.excludeUid(uid);
            else filter.addMatchingUid(uid);
            AudioPlaybackCaptureConfiguration config=filter.addMatchingUsage(AudioAttributes.USAGE_MEDIA)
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
            reaction="";
            if(speech!=null && BuildConfig.DOS_SPEECH && BuildConfig.EMBEDDED_GGUF &&
                    intent.getBooleanExtra("cohost",false)){
                policy.pace(intent.getIntExtra("pace",18));
                core=new EmbeddedGgufRuntime(this);
                voice=new DosVoice(this,text->{if(live.get())reaction=text;});
                reaction="Соведущий · жду завершённую фразу";
            }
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
                    tick();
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
        policy.clear(); stats="";
        if(core!=null){ core.requestCancel(); core.close(); }
        if(voice!=null) voice.close();
        reaction="";
        if(speech!=null) speech.close();
        speech=null;
        if(record!=null){
            try { record.stop(); } catch(IllegalStateException ignored) {}
            if(!workerStarted) record.release();
        }
        if(projection!=null) projection.stop();
        counters=null;
        activeSource=null;
        running=false;
        if(!status.startsWith("Ошибка")) status="Остановлено";
        super.onDestroy();
    }
    private boolean workerStarted;
    static volatile String reaction="";
    private DosVoice voice;
    static volatile String stats="";
    private int phrases,generated,templates;
    private long elapsed;
    private EmbeddedGgufRuntime core;
    private final DosReply policy=new DosReply();
    private void tick(){
        DosSpeech asr=speech;
        if(core==null || asr==null || !live.get()) return;
        long now=SystemClock.elapsedRealtime();
        for(DosReply.Utterance event:asr.drainFinals()){phrases++;policy.observe(event,now);}
        stats="Фраз "+phrases+" · память "+policy.historySize()+"/20 · модель "+generated+" · шаблоны "+templates+" · запрос "+elapsed+" мс\n"+voice.stats();
        DosReply.Line line=policy.poll(now,asr.speaking(),voice.available());
        if(line!=null){
            boolean queued=voice.speak(line.text);
            policy.delivered(line,queued,now);
            if(queued){if(line.model)generated++;else templates++;}
            if(queued) reaction=(line.model?core.selected().label+" · ":"Шаблон · ")+line.text;
        } else if(policy.awaitingSpeech()) {
            reaction=voice.available()?"Жду паузу в речи":"Жду русский офлайн-голос";
        }
        LocalModelCatalog.Model model=BuildConfig.DOS_LITE?LocalModelCatalog.Model.QWEN:LocalModelCatalog.cohostModel(
            getSharedPreferences("models",MODE_PRIVATE).getString("selected",null),
            BuildConfig.MULTI_MODEL_CATALOG);
        DosReply.Turn turn=policy.begin(now,!core.busy());
        if(turn==null)return;
        try {
            if(core.selected()!=model)core.select(model);
            reaction=model.label+" · обдумываю реплику…";
            core.commentRu(turn.phrase,turn.context,raw->{
                elapsed=SystemClock.elapsedRealtime()-turn.started;
                if(!live.get()) return;
                if(!raw.startsWith("DOS_RU ")){
                    policy.complete(turn,"",SystemClock.elapsedRealtime());
                    reaction="Ошибка "+model.label+" · "+raw;
                } else {
                    policy.complete(turn,raw.substring(7).trim(),SystemClock.elapsedRealtime());
                    reaction=policy.awaitingSpeech()?"Ответ готов · жду паузу":"Нет свежего подходящего ответа";
                }
                tick();
            });
        } catch(IllegalStateException busy){
            policy.retry(turn);
            reaction="Движок занят · жду освобождения";
        }
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
