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
    private CheckBox speech;
    private boolean requested;
    private EmbeddedGgufRuntime embedded;
    private LocalModelCore local;
    private int epoch;
    private final Runnable refresh=new Runnable(){
        public void run(){
            status.setText(DosService.status);
            DosSpeech current=DosService.speech;
            subtitles.setText(current==null?"":current.caption());
            speech.setEnabled(!DosService.running);
            if(DosService.running) speech.setChecked(current!=null);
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
        speech=new CheckBox(this);
        speech.setText("Русские субтитры · офлайн");
        speech.setVisibility(BuildConfig.DOS_SPEECH?android.view.View.VISIBLE:android.view.View.GONE);
        requested=state!=null && state.getBoolean("speech");
        speech.setChecked(requested);
        box.addView(speech);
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
        label(box,"Модель получает только уровень и длительность тишины. Ответ на английском относится к моменту запроса.",16);
        button(box,"Выбор и проверка модели",()->startActivity(new Intent(this,LocalCoreActivity.class)));
        button(box,BuildConfig.EMBEDDED_GGUF?"Анализ · встроенная модель":"Анализ · сервер на телефоне",this::analyze);
        result=label(box,"",16);
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("speech",requested);
        super.onSaveInstanceState(state);
    }

    private void begin(){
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
            startForegroundService(new Intent(this,DosService.class).putExtra("grant",data).putExtra("speech",requested));
            result.setText("");
        } catch(RuntimeException e){ result.setText(e.toString()); }
    }

    private void analyze(){
        String sample=DosService.counters;
        if(sample==null){ result.setText("Сначала запустите наблюдение и дождитесь измерения."); return; }
        if((embedded!=null && embedded.busy()) || (local!=null && local.busy())) return;
        int ticket=++epoch;
        String question="Explain the measured audio level and quiet duration in one sentence. Silence threshold is -65 dBFS. Never infer speech, content or cause.";
        result.setText("Анализ…");
        if(BuildConfig.EMBEDDED_GGUF){
            if(embedded==null) embedded=new EmbeddedGgufRuntime(this);
            boolean all=BuildConfig.MULTI_MODEL_CATALOG;
            LocalModelCatalog.Model model=LocalModelCatalog.find(getSharedPreferences("models",MODE_PRIVATE)
                .getString("selected",LocalModelCatalog.defaultModel(all).id));
            if(!LocalModelCatalog.bundled(model,all)) model=LocalModelCatalog.Model.POCKET;
            embedded.select(model);
            embedded.ask(question,sample,text->show(ticket,text));
        } else {
            if(local==null) local=new LocalModelCore();
            local.ask(question,sample,text->show(ticket,text));
        }
    }

    private void show(int ticket,String text){
        if(ticket==epoch) result.setText(text);
    }

    private void closeModel(){
        epoch++;
        if(embedded!=null) embedded.close();
        if(local!=null) local.close();
        embedded=null;
        local=null;
    }
    @Override protected void onResume(){ super.onResume(); ui.post(refresh); }
    @Override protected void onPause(){ ui.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy(){ voice.close(); closeModel(); super.onDestroy(); }
}
