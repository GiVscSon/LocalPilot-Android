package org.localpilot.android;

import android.app.Activity;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.AtomicFile;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only research workspace. No agent permissions, WebView bridge, or model writes. */
public final class ResearchLabActivity extends Activity {
    private static final int PICK_REPORT = 61, MAX_BYTES = 4 * 1024 * 1024;
    private static final int BG = 0xff10151d, TEXT = 0xffe8f1f1, MUTED = 0xff9eb1bf, GREEN = 0xff74e6b9;
    private static final String[] KEYS = {"popTicks","final","stressPopTicks","diversity"};
    private static final String[] LABELS = {"Интегральная численность","Конечная популяция","Стрессовая численность","Разнообразие родословных"};
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout body, chart;
    private TextView notice, source;
    private EditText endpoint;
    private Button importButton;
    private Spinner experiments, metric;
    private JSONObject snapshot;
    private JSONArray rows;
    private AtomicFile cache;
    private boolean disposed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            android.graphics.Insets s=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(s.left,s.top,s.right,s.bottom); return i;
        });
        body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18),dp(18),dp(18),dp(28));
        scroll.addView(body); setContentView(scroll); scroll.requestApplyInsets();
        cache=new AtomicFile(new File(getFilesDir(),"research-snapshot-v1.json"));
        label(body,"Research Lab · исследовательская лаборатория",24,GREEN);
        label(body,"Общие проекты, отчёты и измерения. Этот экран не запускает игры, обучение или симуляцию.",14,MUTED);
        endpoint=new EditText(this);
        endpoint.setSingleLine(true); endpoint.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setTextColor(TEXT); endpoint.setHintTextColor(MUTED); endpoint.setHint("https://адрес-лаборатории");
        endpoint.setText(getPreferences(MODE_PRIVATE).getString("https_origin",""));
        body.addView(endpoint);
        button("Открыть онлайн-лабораторию",()->openOnline(false));
        button("Открыть JSON-снимок в браузере",()->openOnline(true));
        label(body,"Вход в защищённую лабораторию выполняется в обычном браузере. Сохраните JSON-снимок и импортируйте его ниже для автономных графиков.",13,MUTED);
        importButton=button("Импортировать отчёт snapshot.json",this::pick);
        notice=label(body,"Нет импортированных измерений.",14,MUTED);
        source=label(body,"",12,MUTED);
        experiments=new Spinner(this); metric=new Spinner(this);
        body.addView(experiments);body.addView(metric);
        setOptions(metric,Arrays.asList(LABELS));
        chart=new LinearLayout(this);chart.setOrientation(LinearLayout.VERTICAL);body.addView(chart);
        AdapterView.OnItemSelectedListener redraw=new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View view,int position,long id){renderChart();}
            public void onNothingSelected(AdapterView<?> parent){renderChart();}
        };
        experiments.setOnItemSelectedListener(redraw); metric.setOnItemSelectedListener(redraw);
        button("Назад",this::finish);
        load(null);
    }
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView label(LinearLayout parent,String value,int size,int color){
        TextView v=new TextView(this);v.setText(value);v.setTextSize(size);v.setTextColor(color);
        v.setPadding(0,dp(7),0,dp(7));parent.addView(v);return v;
    }
    private Button button(String value,Runnable action){
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setOnClickListener(v->action.run());body.addView(b);return b;
    }
    private void setOptions(Spinner spinner,List<String> list){
        ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,list);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spinner.setAdapter(a);
    }
    // Accept only a user-configured HTTPS origin, never credentials, query, fragment or local scheme.
    static String origin(String input) throws Exception {
        URI u=new URI(input.trim());
        if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getRawUserInfo()!=null||
            u.getRawQuery()!=null||u.getRawFragment()!=null||(u.getPort()!=-1&&u.getPort()!=443)||
            !(u.getRawPath()==null||u.getRawPath().isEmpty()||"/".equals(u.getRawPath())))
            throw new IllegalArgumentException("Требуется HTTPS-адрес сайта без пути и параметров");
        return new URI("https",null,u.getHost(),u.getPort(),null,null,null).toASCIIString();
    }
    private void openOnline(boolean json){
        try{
            String url=origin(endpoint.getText().toString());
            getPreferences(MODE_PRIVATE).edit().putString("https_origin",url).apply();
            startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url+(json?"/snapshot.json":"/"))));
        }catch(ActivityNotFoundException e){notice.setText("Не найден браузер.");}
        catch(Exception e){notice.setText("Введите действительный HTTPS-адрес лаборатории.");}
    }
    private void pick(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/json","text/plain","application/octet-stream"});
        try{startActivityForResult(i,PICK_REPORT);}catch(ActivityNotFoundException e){notice.setText("Нет системного выбора файлов.");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==PICK_REPORT&&result==RESULT_OK&&data!=null&&data.getData()!=null)load(data.getData());
    }
    private static byte[] readBounded(InputStream in) throws IOException {
        if(in==null)throw new IOException("Файл недоступен");
        try(InputStream source=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[8192];int n;
            while((n=source.read(b))!=-1){if(out.size()+n>MAX_BYTES)throw new IOException("Снимок больше 4 МиБ");out.write(b,0,n);}
            return out.toByteArray();
        }
    }
    private static String checkedText(JSONObject j,String key,int max)throws JSONException{
        Object v=j.get(key);
        if(!(v instanceof String)||((String)v).isBlank()||((String)v).length()>max)throw new JSONException("Invalid "+key);
        return (String)v;
    }
    private static Double number(JSONObject j,String key)throws JSONException{
        if(!j.has(key)||j.isNull(key))return null;
        Object v=j.get(key);if(!(v instanceof Number))throw new JSONException("Invalid "+key);
        double x=((Number)v).doubleValue();if(!Double.isFinite(x)||x<0)throw new JSONException("Invalid "+key);
        return x;
    }
    static JSONObject validate(byte[] bytes)throws Exception {
        if(bytes.length==0||bytes.length>MAX_BYTES)throw new JSONException("Invalid size");
        JSONTokener t=new JSONTokener(new String(bytes,StandardCharsets.UTF_8));
        Object parsed=t.nextValue();
        if(!(parsed instanceof JSONObject)||t.nextClean()!=0)throw new JSONException("Invalid JSON");
        JSONObject j=(JSONObject)parsed;
        Object schema=j.get("schema");if(!(schema instanceof Number)||((Number)schema).doubleValue()!=1)throw new JSONException("Unsupported schema");
        Instant.parse(checkedText(j,"checkedAt",80));checkedText(j,"source",300);
        JSONArray e=j.getJSONArray("experiments");
        if(e.length()==0||e.length()>100)throw new JSONException("Invalid experiment count");
        Set<String> ids=new HashSet<>();
        for(int n=0;n<e.length();n++){
            JSONObject item=e.getJSONObject(n);
            if(!ids.add(checkedText(item,"id",150)))throw new JSONException("Duplicate experiment");
            checkedText(item,"title",200);checkedText(item,"description",2000);checkedText(item,"status",2000);
            JSONArray modes=item.getJSONArray("modes");
            if(modes.length()==0||modes.length()>100)throw new JSONException("Invalid mode count");
            boolean measured=false;
            for(int m=0;m<modes.length();m++){
                JSONObject mode=modes.getJSONObject(m);checkedText(mode,"name",200);
                for(String key:KEYS)if(number(mode,key)!=null)measured=true;
            }
            if(!measured)throw new JSONException("No measurements");
        }
        return j;
    }
    private void load(Uri uri){
        importButton.setEnabled(false);notice.setText(uri==null?"Проверяю локальный снимок…":"Проверяю импорт…");
        worker.execute(()->{
            try{
                byte[] bytes=readBounded(uri==null?cache.openRead():getContentResolver().openInputStream(uri));
                JSONObject next=validate(bytes);
                if(uri!=null){
                    FileOutputStream out=null;
                    try{out=cache.startWrite();out.write(bytes);cache.finishWrite(out);}
                    catch(IOException e){if(out!=null)cache.failWrite(out);throw e;}
                }
                runOnUiThread(()->{if(!disposed){snapshot=next;renderSnapshot();importButton.setEnabled(true);notice.setText("Локальный проверенный снимок схемы 1. Не живой поток.");}});
            }catch(Exception e){
                runOnUiThread(()->{if(!disposed){notice.setText(uri==null?"Нет доступного корректного локального снимка.":"Импорт отклонён; прежний снимок не изменён.");importButton.setEnabled(true);}});
            }
        });
    }
    private void renderSnapshot(){
        rows=snapshot.optJSONArray("experiments");List<String> names=new ArrayList<>();
        for(int n=0;n<rows.length();n++)names.add(rows.optJSONObject(n).optString("title"));
        source.setText(snapshot.optString("source")+"\nВремя публикации: "+snapshot.optString("checkedAt"));
        setOptions(experiments,names);renderChart();
    }
    private void renderChart(){
        chart.removeAllViews();int n=experiments.getSelectedItemPosition(), k=metric.getSelectedItemPosition();
        if(rows==null||n<0||n>=rows.length()||k<0||k>=KEYS.length)return;
        JSONObject e=rows.optJSONObject(n);JSONArray modes=e.optJSONArray("modes");
        label(chart,e.optString("description"),14,MUTED);label(chart,LABELS[k],17,GREEN);
        double max=0;
        for(int m=0;m<modes.length();m++){double v=modes.optJSONObject(m).optDouble(KEYS[k],Double.NaN);if(Double.isFinite(v))max=Math.max(max,v);}
        int shown=0;
        for(int m=0;m<modes.length();m++){
            JSONObject mode=modes.optJSONObject(m);double v=mode.optDouble(KEYS[k],Double.NaN);
            if(!Double.isFinite(v))continue;
            label(chart,mode.optString("name")+" · "+String.format(Locale.getDefault(),"%,.3f",v),14,TEXT);
            ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);bar.setProgress(max>0?(int)Math.round(1000*v/max):0);
            bar.setProgressTintList(ColorStateList.valueOf(GREEN));bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xff344451));
            chart.addView(bar,new LinearLayout.LayoutParams(-1,dp(12)));shown++;
        }
        if(shown==0)label(chart,"Нет измерений этой метрики",14,MUTED);
        label(chart,e.optString("status"),13,MUTED);
    }
    @Override protected void onDestroy(){disposed=true;worker.shutdown();super.onDestroy();}
}
