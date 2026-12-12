package org.localpilot.android;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.content.pm.ResolveInfo;
import java.util.*;
import android.os.*;
import android.widget.*;

public final class DosActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView status, result, subtitles;
    private DosVoice voice;
    private CheckBox speech, cohost;
    private TextView reply,download,stats;
    private Spinner pace;
    private String source;
    private Button picker, start;
    private TextView sourceHint;

    private void displaySource(){
        boolean all="*".equals(source);
        String name="Все доступные медиа";
        if(!all){
            try { name=getPackageManager().getApplicationInfo(source,0).loadLabel(getPackageManager()).toString(); }
            catch(PackageManager.NameNotFoundException gone){name="Недоступно · "+source;}
        }
        picker.setText("Источник · "+name+" ▾");
        sourceHint.setText(all?
            "Может звучать несколько приложений сразу. После запуска откройте любой эфир. Чтобы слышать только одно приложение, выберите его выше.":
            "Захват только из "+name+". После запуска откройте там любой канал или видео.");
        start.setText(all?"Начать анализ всех медиа":"Начать анализ · "+name);
    }

    private void chooseSource(){
        if(DosService.running)return;
        PackageManager pm=getPackageManager();
        Intent apps=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String,String> entries=new HashMap<>();
        for(ResolveInfo item:pm.queryIntentActivities(apps,0)){
            if(item.activityInfo==null || item.activityInfo.applicationInfo.uid==android.os.Process.myUid())continue;
            String pkg=item.activityInfo.packageName;
            entries.put(pkg,item.loadLabel(pm).toString());
        }
        List<String> keys=new ArrayList<>(entries.keySet());
        keys.sort((x,y)->entries.get(x).compareToIgnoreCase(entries.get(y)));
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        EditText search=new EditText(this);
        search.setSingleLine(true);
        search.setHint("Название или пакет");
        panel.addView(search);
        ListView list=new ListView(this);
        panel.addView(list,new LinearLayout.LayoutParams(-1,(int)(getResources().getDisplayMetrics().heightPixels*0.55)));
        ArrayList<String> visible=new ArrayList<>();
        ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_list_item_1);
        list.setAdapter(adapter);
        Runnable update=()->{
            String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
            visible.clear();
            adapter.clear();
            visible.add("*");
            adapter.add("Все доступные медиа");
            for(String key:keys){
                String title=entries.get(key)+"\n"+key;
                if(title.toLowerCase(Locale.ROOT).contains(query)){visible.add(key);adapter.add(title);}
            }
        };
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){update.run();}
        });
        update.run();
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
            .setTitle("Откуда брать звук").setView(panel).setNegativeButton("Отмена",null).create();
        list.setOnItemClickListener((parent,view,pos,id)->{
            if(DosService.running)return;
            source=visible.get(pos);
            getPreferences(MODE_PRIVATE).edit().putString("source",source).apply();
            displaySource();
            dialog.dismiss();
        });
        dialog.show();

    }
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
            picker.setEnabled(!DosService.running);
            start.setEnabled(!DosService.running);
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
        label(box,"DOS LIVE · Трансляции",25);
        source=DosService.activeSource;
        if(source==null) source=state==null?getPreferences(MODE_PRIVATE).getString("source","*"):state.getString("source","*");
        picker=new Button(this);
        picker.setAllCaps(false);
        picker.setOnClickListener(view->chooseSource());
        box.addView(picker);
        sourceHint=label(box,"",16);
        label(box,"Без микрофона. Доступен только разрешённый приложениями звук.",14);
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
        start=new Button(this);
        start.setAllCaps(false);
        start.setOnClickListener(view->{requested=speech.isChecked();begin();});
        box.addView(start);
        displaySource();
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
        button(box,BuildConfig.EMBEDDED_GGUF?"Объяснить уровень звука":"Анализ · сервер на телефоне",this::analyze);
        result=label(box,"",16);
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("source",source);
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
            startForegroundService(new Intent(this,DosService.class).putExtra("source",source).putExtra("grant",data).putExtra("pace",pace.getSelectedItemPosition()==0?8:pace.getSelectedItemPosition()==2?30:18).putExtra("speech",requested).putExtra("cohost",cohost.isChecked()));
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
