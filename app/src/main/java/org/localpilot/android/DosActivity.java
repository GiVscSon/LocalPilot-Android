package org.localpilot.android;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.*;
import android.widget.*;

public final class DosActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView status, result, subtitles;
    private DosVoice voice;
    private CheckBox speech, cohost;
    private TextView reply,download,stats;
    private Spinner pace;
    private boolean requested;
    private EmbeddedGgufRuntime embedded;
    private LocalModelCore local;
    private int epoch;
    private long analysisSession;
    private boolean inFlight;
    private final DosWait queue=new DosWait();
    private final Runnable refresh=new Runnable(){
        public void run(){
            status.setText(DosService.status);
            DosSpeech current=DosService.speech;
            subtitles.setText(current==null?"":current.caption());
            reply.setText(DosService.reaction);
            stats.setText(DosService.stats);
            pace.setEnabled(!DosService.running);
            if(download!=null)download.setText(DosDownload.status.isEmpty()?
              (DosDownload.ready(getNoBackupFilesDir())?"Модели установлены":"Qwen + Vosk · около 609 МБ по Wi-Fi"):DosDownload.status);
            cohost.setEnabled(!DosService.running);
            if(DosService.running) cohost.setChecked(!DosService.reaction.isEmpty());
            speech.setEnabled(!DosService.running);
            if(DosService.running) speech.setChecked(current!=null);
            if(inFlight && (!DosService.running || analysisSession!=DosService.session)){
                closeModel();
                result.setText("Сеанс завершён");
            }
            if(queue.pending()) dispatchAnalysis();
            ui.postDelayed(this,500);
        }
    };

    private TextView label(LinearLayout box,String text,int size){
        TextView view=new TextView(this);
        view.setTextSize(size);
        view.setText(text);
        view.setPadding(0,20,0,20);
        box.addView(view);
        return view;
    }

    private void button(LinearLayout box,String text,Runnable action){
        Button b=new Button(this);
        b.setText(text);
        b.setOnClickListener(v->{
            try { action.run(); }
            catch(Exception e){ result.setText(e.toString()); }
        });
        box.addView(b);
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(36,36,36,36);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(box);
        scroll.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()
                |android.view.WindowInsets.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        setContentView(scroll);
        label(box,"DOS LIVE · Twitch",26);
        label(box,"Только звук приложения Twitch. Без микрофона и записи на диск. Перед запуском остановите игровой захват.",16);
        status=label(box,DosService.status,20);
        if(BuildConfig.DOS_LITE){
            download=label(box,"",16);
            button(box,"Скачать / продолжить модели",()->{
                if(!DosService.running) DosDownload.start(getNoBackupFilesDir());
                else result.setText("Сначала остановите наблюдение");
            });
            button(box,"Пауза загрузки",()->{if(DosDownload.busy)DosDownload.paused=true;});
        }
        speech=new CheckBox(this);
        speech.setText("Русские субтитры · офлайн");
        speech.setVisibility(BuildConfig.DOS_SPEECH?android.view.View.VISIBLE:android.view.View.GONE);
        requested=state!=null && state.getBoolean("speech");
        speech.setChecked(requested);
        box.addView(speech);
        cohost=new CheckBox(this);
        cohost.setText("Голосовой соведущий · выбранная модель + русский голос");
        cohost.setVisibility(BuildConfig.DOS_SPEECH?android.view.View.VISIBLE:android.view.View.GONE);
        cohost.setChecked(state!=null && state.getBoolean("cohost"));
        cohost.setOnCheckedChangeListener((v,on)->{ if(on) speech.setChecked(true); });
        speech.setOnCheckedChangeListener((v,on)->{ if(!on) cohost.setChecked(false); });
        box.addView(cohost);
        pace=new Spinner(this);
        pace.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,
            new String[]{"Часто · 8 с","Обычно · 18 с","Редко · 30 с"}));
        pace.setSelection(getPreferences(MODE_PRIVATE).getInt("pace",1));
        if(BuildConfig.DOS_SPEECH)box.addView(pace);
        stats=label(box,"",15);
        reply=label(box,"",17);
        button(box,"Запустить наблюдение",()->{ requested=speech.isChecked(); begin(); });
        button(box,"Открыть Arrowwoods",()->startActivity(new Intent(Intent.ACTION_VIEW,
            Uri.parse("https://www.twitch.tv/arrowwoods")).setPackage("tv.twitch.android.app")));
        button(box,"Стоп",()->{
            voice.stop();
            stopService(new Intent(this,DosService.class));
            closeModel();
            result.setText("");
        });
        subtitles=label(box,"",21);
        subtitles.setFreezesText(false);
        voice=new DosVoice(this,text->result.setText(text));
        button(box,"Проверить голос",()->voice.speak("Проверка голоса. Локальный режим включён."));
        if(BuildConfig.DOS_SPEECH) button(box,"Озвучить последнюю фразу",()->{
            DosSpeech current=DosService.speech;
            String text=current==null?"":current.phrase();
            if(text.isEmpty()) result.setText("Пока нет завершённой фразы");
            else voice.speak(text);
        });
        label(box,"Соведущий обрабатывает речь на телефоне. Кнопка анализа ниже проверяет только уровень звука и тишину на английском.",16);
        if(!BuildConfig.DOS_LITE)button(box,"Выбор и проверка модели",()->startActivity(new Intent(this,LocalCoreActivity.class)));
        button(box,BuildConfig.EMBEDDED_GGUF?"Анализ · встроенная модель":"Анализ · сервер на телефоне",this::analyze);
        result=label(box,"",16);
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("speech",requested);
        state.putBoolean("cohost",cohost.isChecked());
        super.onSaveInstanceState(state);
    }

    private void begin(){
        if(BuildConfig.DOS_LITE && requested && (DosDownload.busy||!DosDownload.ready(getNoBackupFilesDir()))){
            result.setText("Завершите загрузку Qwen и Vosk");return;
        }
        getPreferences(MODE_PRIVATE).edit().putInt("pace",pace.getSelectedItemPosition()).apply();
        if(DosService.running) return;
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                !=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS},41);
        } else if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},41);
        } else consent();
    }

    private void consent(){
        startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(),42);
    }

    @Override public void onRequestPermissionsResult(int code,String[] names,int[] grants){
        super.onRequestPermissionsResult(code,names,grants);
        if(code!=41) return;
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) consent();
        else result.setText("Нет разрешения на звук");
    }

    @Override protected void onActivityResult(int code,int outcome,Intent data){
        super.onActivityResult(code,outcome,data);
        if(code!=42) return;
        if(outcome!=RESULT_OK || data==null) { result.setText("Захват отменён"); return; }
        try {
            startForegroundService(new Intent(this,DosService.class).putExtra("grant",data).putExtra("pace",pace.getSelectedItemPosition()==0?8:pace.getSelectedItemPosition()==2?30:18).putExtra("speech",requested).putExtra("cohost",cohost.isChecked()));
            result.setText("");
        } catch(RuntimeException e){ result.setText(e.toString()); }
    }

    private void analyze(){
        if(inFlight || queue.pending()) return;
        if(DosService.counters==null){
            result.setText("Сначала запустите наблюдение и дождитесь измерения.");
            return;
        }
        if(BuildConfig.EMBEDDED_GGUF && embedded==null) embedded=new EmbeddedGgufRuntime(this);
        queue.begin(SystemClock.elapsedRealtime(),DosService.session);
        dispatchAnalysis();
    }

    private void dispatchAnalysis(){
        String sample=DosService.counters;
        boolean busy=embedded!=null?embedded.busy():local!=null && local.busy();
        switch(queue.poll(SystemClock.elapsedRealtime(),DosService.session,
                DosService.running && sample!=null,busy)){
            case IDLE: return;
            case STOPPED: result.setText("Наблюдение остановлено"); return;
            case EXPIRED: result.setText("Движок занят более 15 с. Завершите проверку модели и повторите анализ."); return;
            case WAIT: result.setText("Движок занят. Повторю автоматически в течение 15 с."); return;
            case RUN: break;
        }
        int ticket=++epoch;
        analysisSession=DosService.session;
        try {
        String question="Explain the measured audio level and quiet duration in one sentence. Silence threshold is -65 dBFS. Never infer speech, content or cause.";
        result.setText("Анализ…");
        if(BuildConfig.EMBEDDED_GGUF){

            boolean all=BuildConfig.MULTI_MODEL_CATALOG;
            LocalModelCatalog.Model model=BuildConfig.DOS_LITE?LocalModelCatalog.Model.QWEN:LocalModelCatalog.find(getSharedPreferences("models",MODE_PRIVATE)
                .getString("selected",LocalModelCatalog.defaultModel(all).id));
            if(!BuildConfig.DOS_LITE&&!LocalModelCatalog.bundled(model,all)) model=LocalModelCatalog.Model.POCKET;
            if(embedded.selected()!=model) embedded.select(model);
            embedded.ask(question,sample,text->show(ticket,text));
        } else {
            if(local==null) local=new LocalModelCore();
            local.ask(question,sample,text->show(ticket,text));
        }
        inFlight=true;
        queue.clear();
        } catch(IllegalStateException contention){
            result.setText("Движок пока недоступен. Повторю автоматически.");
        } catch(RuntimeException failure){
            queue.clear();
            result.setText("Анализ недоступен · "+failure.getMessage());
        }
    }

    private void show(int ticket,String text){
        if(ticket!=epoch) return;
        inFlight=false;
        result.setText(DosService.running && analysisSession==DosService.session?text:"Сеанс завершён");
    }

    private void closeModel(){
        epoch++;
        queue.clear();
        inFlight=false;
        if(embedded!=null){ embedded.requestCancel(); embedded.close(); }
        if(local!=null) local.close();
        embedded=null;
        local=null;
    }
    @Override protected void onResume(){ super.onResume(); ui.post(refresh); }
    @Override protected void onPause(){ ui.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy(){ voice.close(); closeModel(); super.onDestroy(); }
}
