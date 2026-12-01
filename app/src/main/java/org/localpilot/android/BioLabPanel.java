package org.localpilot.android;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import org.localpilot.shared.StudentPolicyNet;
import org.localpilot.shared.BioLabNativePolicy;
import org.localpilot.shared.BioLabPpoReplay;
import org.localpilot.shared.BioLabPpoTrainer;
import org.localpilot.shared.PpoGaeTrainer;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;

/** Offline, read-only view of the existing Microcosm experiment.
 * No Javascript bridge, no network, no Android/NES input or trainer.
 * Explicit native inference uses the same StudentPolicyNet class as LocalPilot.
 * The original LPS2 parser validates shape and all floats before activation.
 */
final class BioLabPanel extends LinearLayout {
 static final int PICK_WEIGHTS=6036;
 private static final String ASSET="file:///android_asset/biolab/microcosm.html";
 private static final int POLICY_BYTES=35120;
 private final Activity host;
 private final ExecutorService worker;
 private final WebView web;
 private final TextView status;
 private final Button active,saveWorld,restoreWorld,nativePolicy,trainPolicy;
 private boolean trainingBusy;
 private final BioLabWorldStore worldStore;
 private boolean worldBusy;
 private ValueCallback<Uri[]> chooser;
 private boolean ready,closed;
 private volatile long revision;

 BioLabPanel(Activity host,ExecutorService worker){
  super(host);this.host=host;this.worker=worker;
  worldStore=new BioLabWorldStore(host.getFilesDir());
  setOrientation(VERTICAL);
  status=new TextView(host);status.setTextColor(Color.WHITE);
  status.setText("Микрокосм · офлайн · симуляция, не PPO-обучение. STOP останавливает мир.");
  addView(status,new LayoutParams(-1,-2));
  active=new Button(host);active.setAllCaps(false);
  active.setText("Загрузить активные веса LocalPilot (LPS2)");
  active.setEnabled(false);active.setOnClickListener(v->importActive());
  addView(active,new LayoutParams(-1,-2));
  nativePolicy=new Button(host);nativePolicy.setAllCaps(false);
  nativePolicy.setText("CPU StudentPolicyNet · подключить текущую сеть");
  nativePolicy.setEnabled(false);nativePolicy.setOnClickListener(v->connectNativePolicy());
  addView(nativePolicy,new LayoutParams(-1,-2));
  trainPolicy=new Button(host);trainPolicy.setAllCaps(false);
  trainPolicy.setText("PPO · собрать опыт и обучить кандидата");
  trainPolicy.setEnabled(false);trainPolicy.setOnClickListener(v->startTraining());
  addView(trainPolicy,new LayoutParams(-1,-2));
  LinearLayout memory=new LinearLayout(host);
  memory.setOrientation(HORIZONTAL);
  saveWorld=new Button(host);saveWorld.setAllCaps(false);saveWorld.setText("Сохранить мир");
  restoreWorld=new Button(host);restoreWorld.setAllCaps(false);restoreWorld.setText("Восстановить мир");
  saveWorld.setEnabled(false);restoreWorld.setEnabled(false);
  saveWorld.setOnClickListener(v->saveCheckpoint());
  restoreWorld.setOnClickListener(v->restoreCheckpoint());
  memory.addView(saveWorld,new LayoutParams(0,-2,1));
  memory.addView(restoreWorld,new LayoutParams(0,-2,1));
  addView(memory,new LayoutParams(-1,-2));

  web=new WebView(host);web.setBackgroundColor(0xff10101b);web.setVisibility(INVISIBLE);
  WebSettings settings=web.getSettings();
  settings.setJavaScriptEnabled(true);
  settings.setBlockNetworkLoads(true);
  settings.setAllowFileAccess(false);
  settings.setAllowContentAccess(false);
  settings.setAllowFileAccessFromFileURLs(false);
  settings.setAllowUniversalAccessFromFileURLs(false);
  settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
  settings.setJavaScriptCanOpenWindowsAutomatically(false);
  settings.setSupportMultipleWindows(false);
  settings.setDomStorageEnabled(false);
  web.setWebViewClient(new WebViewClient(){
   @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){return true;}
   @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
    if(ASSET.equals(request.getUrl().toString()))return null;
    return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",
      java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
   }
   @Override public void onPageFinished(WebView v,String url){
    if(closed||!ASSET.equals(url))return;
    // A rendered document alone is not proof of world initialization.
    v.evaluateJavascript("document.documentElement.dataset.biolabReady === 'true'",result->{
     if(closed)return;
     ready="true".equals(result);
     if(ready)restoreCheckpoint();
     else finishWorld("STOP: вычислительное ядро Микрокосма не инициализировалось.");
    });
   }
  });
  web.setWebChromeClient(new WebChromeClient(){
   @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> callback,
      FileChooserParams params){
    if(closed||!ready||worldBusy||chooser!=null){callback.onReceiveValue(null);return true;}
    chooser=callback;++revision;
    Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
      .addCategory(Intent.CATEGORY_OPENABLE);
    try{host.startActivityForResult(pick,PICK_WEIGHTS);}
    catch(RuntimeException missing){
     cancelChooser();status.setText("Не удалось открыть выбор файла.");
    }
    return true;
   }
  });
  addView(web,new LayoutParams(-1,0,1));
  web.loadUrl(ASSET);
 }

 private void finishWorld(String message){
  worldBusy=false;trainingBusy=false;
  active.setEnabled(ready);nativePolicy.setEnabled(ready);trainPolicy.setEnabled(ready);saveWorld.setEnabled(ready);restoreWorld.setEnabled(ready);
  web.setVisibility(VISIBLE);
  if(message!=null)status.setText(message);
 }

 private boolean beginWorld(String message){
  if(closed||!ready||worldBusy||chooser!=null)return false;
  worldBusy=true;
  active.setEnabled(false);nativePolicy.setEnabled(false);trainPolicy.setEnabled(false);saveWorld.setEnabled(false);restoreWorld.setEnabled(false);
  status.setText(message);return true;
 }

 private void connectNativePolicy(){
  if(!beginWorld("CPU StudentPolicyNet: готовлю таблицу состояний…"))return;
  final long ticket=++revision;
  web.evaluateJavascript("window.localpilotBioLabNativePolicy.exportPolicy()",value->{
   if(closed||ticket!=revision)return;
   final String encoded;
   try{
    Object parsed=new org.json.JSONTokener(value).nextValue();
    if(!(parsed instanceof String))throw new IOException("policy");
    encoded=(String)parsed;
    if(encoded.length()!=((POLICY_BYTES+2)/3)*4)throw new IOException("size");
   }catch(Exception invalid){finishWorld("Не удалось прочитать текущий LPS2.");return;}
   worker.execute(()->{
    String table=null,sha=null;
    try{
     byte[] bytes=Base64.decode(encoded,Base64.NO_WRAP);
     if(bytes.length!=POLICY_BYTES)throw new IOException("policy size");
     StudentPolicyNet net=StudentPolicyNet.fromBytes(bytes);
     sha=net.sha256();
     table=Base64.encodeToString(BioLabNativePolicy.compute(net,()->ticket!=revision),Base64.NO_WRAP);
    }catch(Exception invalid){/* fail closed, leave world and active models untouched */}
    final String payload=table,digest=sha;
    host.runOnUiThread(()->{
     if(closed||ticket!=revision)return;
     if(payload==null){finishWorld("Нативный расчёт не выполнен; текущая политика не заменена.");return;}
     String script="window.localpilotBioLabNativePolicy.install("+JSONObject.quote(encoded)+","+JSONObject.quote(payload)+")";
     web.evaluateJavascript(script,result->{
      if(closed||ticket!=revision)return;
      finishWorld("true".equals(result)?"CPU StudentPolicyNet подключён · "+digest.substring(0,12)+" · 6400 состояний. Возобновите мир.":"Таблица отклонена: модель изменилась или не прошла сверку.");
     });
    });
   });
  });
 }

 private void startTraining(){
  if(!beginWorld("PPO: проверяю нативную политику и копию мира…"))return;
  trainingBusy=true;
  final long ticket=++revision;
  web.setVisibility(INVISIBLE);
  web.evaluateJavascript("window.localpilotBioLabTrain.begin()",result->{
   if(closed||ticket!=revision)return;
   if(!"true".equals(result)){finishWorld("PPO требует подключённый CPU StudentPolicyNet и фиксированную политику. Отключите коллективный мозг (обучаемые адаптеры). Мир не изменён.");return;}
   collectTrainingTick(ticket,1);
  });
 }

 private void collectTrainingTick(long ticket,int expected){
  if(closed||ticket!=revision)return;
  status.setText("PPO: сбор опыта в копии мира · "+expected+"/9");
  web.evaluateJavascript("window.localpilotBioLabTrain.advance()",payload->{
   if(closed||ticket!=revision)return;
   try{
    if(payload==null||payload.length()>512*1024)throw new IOException("rollout size");
    JSONObject result=new JSONObject(payload);
    if(result.getInt("index")!=expected)throw new IOException("rollout sequence");
    if(expected<9){web.post(()->collectTrainingTick(ticket,expected+1));return;}
    status.setText("PPO + GAE: обучение отдельного кандидата…");
    worker.execute(()->trainCandidate(ticket,payload));
   }catch(Exception invalid){finishWorld("Сбор опыта отклонён; текущий мир и веса не изменены.");}
  });
 }

 private static float[] vector(JSONArray a,int size)throws Exception{
  if(a.length()!=size)throw new IOException("vector size");
  float[] v=new float[size];
  for(int i=0;i<size;i++){
   Object item=a.get(i);
   if(!(item instanceof Number))throw new IOException("number");
   v[i]=((Number)item).floatValue();
   if(!Float.isFinite(v[i]))throw new IOException("nonfinite");
  }
  return v;
 }

 private void trainCandidate(long ticket,String payload){
  Path candidate=null;
  try{
   if(ticket!=revision)return;
   JSONObject result=new JSONObject(payload);
   if(result.getInt("index")!=9||result.getLong("nativeDecisions")<=0)throw new IOException("native rollout required");
   byte[] policy=Base64.decode(result.getString("policy"),Base64.NO_WRAP);
   if(policy.length!=POLICY_BYTES)throw new IOException("policy size");
   StudentPolicyNet net=StudentPolicyNet.fromBytes(policy);
   JSONArray rows=result.getJSONArray("trajectories");
   if(rows.length()<1||rows.length()>32)throw new IOException("trajectory count");
   List<BioLabPpoReplay.Trajectory> trajectories=new ArrayList<>();
   for(int i=0;i<rows.length();i++){
    JSONObject tr=rows.getJSONObject(i);
    JSONArray steps=tr.getJSONArray("steps");
    if(steps.length()<1||steps.length()>8)throw new IOException("step count");
    List<BioLabPpoReplay.Step> path=new ArrayList<>();
    for(int j=0;j<steps.length();j++){
     JSONObject row=steps.getJSONObject(j);
     path.add(new BioLabPpoReplay.Step(row.getLong("tick"),vector(row.getJSONArray("obs"),64),
       row.getInt("mask"),vector(row.getJSONArray("offset"),6),row.getInt("action"),
       row.getDouble("logp"),(float)row.getDouble("value"),(float)row.getDouble("reward")));
    }
    boolean terminal=tr.getBoolean("terminal");
    JSONObject boot=terminal?null:tr.getJSONObject("bootstrap");
    trajectories.add(new BioLabPpoReplay.Trajectory(tr.getLong("id"),path,terminal,
      boot==null?null:vector(boot.getJSONArray("obs"),64),boot==null?0:boot.getInt("mask"),
      boot==null?null:vector(boot.getJSONArray("offset"),6)));
   }
   BioLabPpoReplay.Batch batch=new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,net.sha256(),trajectories);
   candidate=host.getFilesDir().toPath().resolve("biolab/models/candidates/biolab-"+java.util.UUID.randomUUID()+".lps2");
   PpoGaeTrainer.Report report=BioLabPpoTrainer.updateBioLabCandidate(net,batch,candidate,PpoGaeTrainer.DEFAULT,()->ticket!=revision);
   final Path output=candidate;
   if(ticket!=revision){Files.deleteIfExists(output);return;}
   host.runOnUiThread(()->{
    if(closed||ticket!=revision){
     worker.execute(()->{try{Files.deleteIfExists(output);}catch(IOException ignored){}});
     return;
    }
    finishWorld("PPO: "+report.eligibleSteps()+" переходов · "+report.changedParameters()+" параметров изменено · "+
      report.adamUpdates()+" обновлений · KL="+report.lastApproxKl()+" · кандидат сохранён, НЕ активирован. "+output.getFileName());
   });
  }catch(Exception rejected){
   if(candidate!=null)try{Files.deleteIfExists(candidate);}catch(IOException ignored){}
   host.runOnUiThread(()->{
    if(!closed&&ticket==revision)finishWorld("PPO отклонён: нет достаточного проверенного опыта или кандидат не прошёл контроль.");
   });
  }
 }

 private void saveCheckpoint(){
  if(!beginWorld("Сохраняю мир LPBIOLAB1…"))return;
  long ticket=++revision;
  web.evaluateJavascript("window.localpilotBioLabCheckpoint.snapshot()",payload->{
   if(closed||ticket!=revision)return;
   if(payload==null||payload.length()>BioLabWorldStore.MAX_BYTES||!payload.startsWith("{")){
    finishWorld("Не удалось получить состояние мира. Старое сохранение не изменено.");return;
   }
   worker.execute(()->{
    String message;
    try{
     JSONObject envelope=new JSONObject(payload);
     if(!"LPBIOLAB_SESSION1".equals(envelope.getString("format")))throw new IOException("session format");
     worldStore.save(payload);
     message="Мир сохранён во внутренней памяти. Симуляция на паузе.";
    }catch(Exception failure){message="Сохранение не выполнено. Проверьте свободное место.";}
    final String result=message;
    host.runOnUiThread(()->{if(!closed&&ticket==revision)finishWorld(result);});
   });
  });
 }

 private void restoreCheckpoint(){
  if(!beginWorld("Проверяю локальное сохранение…"))return;
  long ticket=++revision;
  web.setVisibility(INVISIBLE);
  web.evaluateJavascript("document.dispatchEvent(new Event('localpilot-stop'));",null);
  worker.execute(()->{
   String saved=null,error=null;
   try{saved=worldStore.load();}
   catch(IOException|RuntimeException invalid){error="Сохранение повреждено. Текущий мир не заменён.";}
   final String payload=saved,problem=error;
   host.runOnUiThread(()->{
    if(closed||ticket!=revision)return;
    if(problem!=null){finishWorld(problem);return;}
    if(payload==null){finishWorld("Сохранённого мира пока нет. Можно начать новый эксперимент.");return;}
    web.evaluateJavascript("window.localpilotBioLabCheckpoint.restore(JSON.parse("+JSONObject.quote(payload)+"))",result->{
     if(closed||ticket!=revision)return;
     finishWorld("true".equals(result)?"Мир восстановлен. Нажмите Продолжить для эволюции.":"Сохранение несовместимо. Текущий мир не заменён.");
    });
   });
  });
 }

 private void cancelChooser(){
  ValueCallback<Uri[]> callback=chooser;chooser=null;
  if(callback!=null)callback.onReceiveValue(null);
 }

 void fileResult(int result,Intent data){
  // Never grant the page a content:// or file:// URI. The native host reads
  // exactly one user-chosen checkpoint and transfers only bounded bytes.
  if(chooser==null)return;
  cancelChooser();
  if(closed||result!=Activity.RESULT_OK||data==null||data.getData()==null)return;
  Uri uri=data.getData();
  if(!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())){
   status.setText("Требуется файл из системного выбора документов.");return;
  }
  load("Выбранные веса LPS2",()->host.getContentResolver().openInputStream(uri));
 }

 private void importActive(){
  File file=new File(host.getFilesDir(),
    "localpilot_vault/models/active/student-homebrew-v1.weights.bin");
  load("Активные веса LocalPilot · эксперимент",()->new FileInputStream(file));
 }

 private interface Source {InputStream open() throws IOException;}

 private void load(String name,Source source){
  if(closed||!ready||worldBusy)return;
  long ticket=++revision;
  status.setText("Читаю копию LPS2. Активные веса NES не изменяются.");
  worker.execute(()->{
   String encoded=null,error=null;
   try(InputStream in=source.open()){
    if(in==null)throw new IOException("missing stream");
    byte[] bytes=new byte[POLICY_BYTES];
    int total=0;
    while(total<bytes.length){
     int n=in.read(bytes,total,bytes.length-total);
     if(n<=0)throw new IOException("short file");total+=n;
    }
    if(in.read()!=-1)throw new IOException("oversize file");
    encoded=Base64.encodeToString(bytes,Base64.NO_WRAP);
   }catch(IOException|RuntimeException invalid){error="Нет доступного LPS2 с шестью действиями и точным размером.";}
   final String payload=encoded,problem=error;
   host.runOnUiThread(()->{
    if(closed||ticket!=revision||!ready)return;
    if(problem!=null){status.setText(problem);return;}
    // JSON quoting prevents a file name or payload becoming executable source.
    String script="document.dispatchEvent(new CustomEvent('localpilot-import',{detail:{name:"
      +JSONObject.quote(name)+",data:"+JSONObject.quote(payload)+"}}));";
    web.evaluateJavascript(script,null);
    status.setText("Копия передана в Микрокосм; результат проверки показан в симуляции. Перенос навыка не доказан.");
   });
  });
 }

 void pauseSimulation(){
  if(closed)return;
  // Do not touch the timers of NES or other WebViews in the process.
  if(trainingBusy){++revision;finishWorld("PPO остановлен. Кандидат не активирован.");}
  if(ready)web.evaluateJavascript("document.dispatchEvent(new Event('localpilot-stop'));",null);
  web.onPause();
 }
 void resumeView(){if(!closed)web.onResume();}
 void stopSimulation(){++revision;cancelChooser();pauseSimulation();if(!closed)finishWorld("STOP: симуляция на паузе.");}
 void close(){
  if(closed)return;
  ++revision;closed=true;cancelChooser();
  web.stopLoading();removeView(web);web.destroy();
 }
}
