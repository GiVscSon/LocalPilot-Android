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
import org.localpilot.shared.ResearchCoordinator;
import org.localpilot.shared.BioLabResearchMemory;
import org.localpilot.shared.BioLabLpbt2Store;
import org.localpilot.shared.BioLabFrozenPpo;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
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
 private final Button active,saveWorld,restoreWorld,nativePolicy,trainPolicy,researchButton;
 private final ResearchCoordinator research=ResearchCoordinator.process();
 private ResearchCoordinator.Lease researchRun;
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
  researchButton=new Button(host);researchButton.setAllCaps(false);
  researchButton.setText("Исследование · CPU → PPO → сравнение");
  researchButton.setEnabled(false);researchButton.setOnClickListener(v->startResearch());
  addView(researchButton,new LayoutParams(-1,-2));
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
  if(researchRun!=null){research.cancel(researchRun);researchRun=null;}
  worldBusy=false;trainingBusy=false;
  active.setEnabled(ready);nativePolicy.setEnabled(ready);trainPolicy.setEnabled(ready);researchButton.setEnabled(ready);saveWorld.setEnabled(ready);restoreWorld.setEnabled(ready);
  web.setVisibility(VISIBLE);
  if(message!=null)status.setText(message);
 }

 private boolean beginWorld(String message){
  if(closed||!ready||worldBusy||chooser!=null)return false;
  worldBusy=true;
  active.setEnabled(false);nativePolicy.setEnabled(false);trainPolicy.setEnabled(false);researchButton.setEnabled(false);saveWorld.setEnabled(false);restoreWorld.setEnabled(false);
  status.setText(message);return true;
 }

 private void startResearch(){
  if(closed||!ready||worldBusy||chooser!=null)return;
  researchRun=research.beginBioLab();
  if(researchRun==null){status.setText("Другое исследование ещё выполняется.");return;}
  connectNativePolicy();
 }

 private void connectNativePolicy(){
  if(!beginWorld("CPU StudentPolicyNet: готовлю таблицу состояний…")){
   if(researchRun!=null){research.cancel(researchRun);researchRun=null;}
   return;
  }
  if(researchRun!=null){trainingBusy=true;web.setVisibility(INVISIBLE);}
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
      if("true".equals(result)&&researchRun!=null){
       if(!research.advance(researchRun,ResearchCoordinator.Phase.COLLECT)){finishWorld("Исследование отменено.");return;}
       beginTraining(ticket);return;
      }
      finishWorld("true".equals(result)?"CPU StudentPolicyNet подключён · "+digest.substring(0,12)+" · 6400 состояний. Возобновите мир.":"Таблица отклонена: модель изменилась или не прошла сверку.");
     });
    });
   });
  });
 }

 private void startTraining(){
  if(!beginWorld("PPO: проверяю нативную политику и копию мира…"))return;
  trainingBusy=true;
  beginTraining(++revision);
 }
 private void beginTraining(long ticket){
  web.setVisibility(INVISIBLE);
  web.evaluateJavascript("window.localpilotBioLabTrain.begin("+(researchRun!=null)+")",result->{
   if(closed||ticket!=revision)return;
   if(!"true".equals(result)){finishWorld("PPO требует CPU StudentPolicyNet. Для исследования допустимы выключенный мозг или collective_roles; ручное PPO требует выключенного мозга. Мир не изменён.");return;}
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
    if(researchRun!=null&&!research.advance(researchRun,ResearchCoordinator.Phase.TRAIN))throw new IOException("research lease");
    status.setText("PPO + GAE: обучение отдельного кандидата…");
    final boolean researchMemory=researchRun!=null;
    worker.execute(()->trainCandidate(ticket,payload,researchMemory));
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

 private void trainCandidate(long ticket,String payload,boolean researchMemory){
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
   List<BioLabLpbt2Store.Record> memoryRows=new ArrayList<>();
   final boolean frozen=result.getBoolean("frozen");
   if(result.getInt("adapterMode")!=(frozen?3:0)||frozen&&!researchMemory)throw new IOException("frozen mode admission");
   java.util.Map<String,float[]> frozenWeights=new java.util.HashMap<>();
   List<BioLabFrozenPpo.Track> frozenTracks=new ArrayList<>();
   if(frozen){
    JSONArray snapshot=result.getJSONArray("snapshot");
    if(snapshot.length()<1||snapshot.length()>288)throw new IOException("snapshot size");
    for(int i=0;i<snapshot.length();i++){
     JSONArray entry=snapshot.getJSONArray(i);
     if(entry.length()!=2||frozenWeights.put(entry.getString(0),vector(entry.getJSONArray(1),24))!=null)throw new IOException("snapshot entry");
    }
   }
   for(int i=0;i<rows.length();i++){
    JSONObject tr=rows.getJSONObject(i);
    JSONArray steps=tr.getJSONArray("steps");
    if(steps.length()<1||steps.length()>8)throw new IOException("step count");
    List<BioLabPpoReplay.Step> path=new ArrayList<>();
    boolean terminal=tr.getBoolean("terminal");
    List<BioLabLpbt2Store.Record> frozenRows=new ArrayList<>();
    for(int j=0;j<steps.length();j++){
     JSONObject row=steps.getJSONObject(j);
     BioLabPpoReplay.Step step=new BioLabPpoReplay.Step(row.getLong("tick"),vector(row.getJSONArray("obs"),64),
       row.getInt("mask"),vector(row.getJSONArray("offset"),6),row.getInt("action"),
       row.getDouble("logp"),(float)row.getDouble("value"),(float)row.getDouble("reward"));
     path.add(step);
     if(researchMemory){
      if(ticket!=revision)throw new IOException("STOP");
      float[] probs=vector(row.getJSONArray("probs"),6);
      if(frozen){
       frozenRows.add(new BioLabLpbt2Store.Record(Math.toIntExact(step.tick()),Math.toIntExact(tr.getLong("id")),
        row.getInt("colonyId"),row.getInt("roleId"),step.legalMask(),step.action(),terminal&&j==steps.length()-1,
        true,true,3,java.util.Arrays.copyOf(step.observation(),6),step.offsets(),vector(row.getJSONArray("adapterDelta"),6),probs,
        (float)step.oldLogProb(),step.value(),step.reward()));
       continue;
      }
      float[] expected=BioLabPpoReplay.forward(net,step.observation(),step.legalMask(),step.offsets()).probs();
      for(int a=0;a<6;a++)if(Math.abs(probs[a]-expected[a])>2e-6)throw new IOException("behavior vector mismatch");
      memoryRows.add(new BioLabLpbt2Store.Record(Math.toIntExact(step.tick()),Math.toIntExact(tr.getLong("id")),
       row.getInt("colonyId"),row.getInt("roleId"),step.legalMask(),step.action(),terminal&&j==steps.length()-1,
       true,false,0,java.util.Arrays.copyOf(step.observation(),6),step.offsets(),new float[6],probs,
       (float)step.oldLogProb(),step.value(),step.reward()));
     }
    }
    JSONObject boot=terminal?null:tr.getJSONObject("bootstrap");
    if(frozen){
     BioLabFrozenPpo.Tail tail=boot==null?null:new BioLabFrozenPpo.Tail(java.util.Arrays.copyOf(vector(boot.getJSONArray("obs"),64),6),
      boot.getInt("mask"),vector(boot.getJSONArray("offset"),6),vector(boot.getJSONArray("adapterDelta"),6),boot.getInt("colonyId"),boot.getInt("roleId"));
     frozenTracks.add(new BioLabFrozenPpo.Track(Math.toIntExact(tr.getLong("id")),frozenRows,tail));
    }
    trajectories.add(new BioLabPpoReplay.Trajectory(tr.getLong("id"),path,terminal,
      boot==null?null:vector(boot.getJSONArray("obs"),64),boot==null?0:boot.getInt("mask"),
      boot==null?null:vector(boot.getJSONArray("offset"),6)));
   }
   BioLabPpoReplay.Batch batch=new BioLabPpoReplay.Batch(BioLabPpoReplay.CONTRACT,net.sha256(),trajectories);
   final BioLabFrozenPpo.Verified verified=frozen?BioLabFrozenPpo.verify(net,frozenWeights,frozenTracks,PpoGaeTrainer.DEFAULT,()->ticket!=revision):null;
   final BioLabResearchMemory.Receipt receipt;
   if(researchMemory){
    // Full fixed-offset contract, including critic, lineage and bootstrap,
    // must pass before recording anything. The journal is diagnostic only.
    if(!frozen)BioLabPpoReplay.computeTargets(net,batch,PpoGaeTrainer.DEFAULT);
    if(ticket!=revision)return;
    try{receipt=frozen?BioLabResearchMemory.appendFrozen(host.getFilesDir(),policy,verified,()->ticket!=revision):BioLabResearchMemory.append(host.getFilesDir(),policy,memoryRows,()->ticket!=revision);}
    catch(Exception storageFailure){
     host.runOnUiThread(()->{if(!closed&&ticket==revision)finishWorld("LPBT2: запись опыта не подтверждена; исследование остановлено, активные веса сохранены.");});
     return;
    }
    host.runOnUiThread(()->{if(!closed&&ticket==revision)status.setText("LPBT2: "+receipt.written()+" переходов записано · PPO + GAE…");});
   }else receipt=null;
   candidate=host.getFilesDir().toPath().resolve("biolab/models/candidates/biolab-"+java.util.UUID.randomUUID()+".lps2");
   PpoGaeTrainer.Report report=frozen?BioLabFrozenPpo.train(net,verified,candidate,PpoGaeTrainer.DEFAULT,()->ticket!=revision):
    BioLabPpoTrainer.updateBioLabCandidate(net,batch,candidate,PpoGaeTrainer.DEFAULT,()->ticket!=revision);
   final String snapshotSha=frozen?hex(verified.snapshotSha()):"";
   final Path output=candidate;
   final byte[] checkedCandidate=StudentPolicyNet.load(output).toBytes();
   final String base64=Base64.encodeToString(policy,Base64.NO_WRAP),candidate64=Base64.encodeToString(checkedCandidate,Base64.NO_WRAP);
   if(ticket!=revision){Files.deleteIfExists(output);return;}
   host.runOnUiThread(()->{
    if(closed||ticket!=revision){
     worker.execute(()->{try{Files.deleteIfExists(output);}catch(IOException ignored){}});
     return;
    }
    if(researchRun!=null){beginEvaluation(ticket,base64,candidate64,output,report,receipt,snapshotSha);return;}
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

 private static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return s.toString();}
 private void beginEvaluation(long ticket,String base64,String candidate64,Path output,PpoGaeTrainer.Report report,BioLabResearchMemory.Receipt receipt,String snapshotSha){
  final ResearchCoordinator.Lease lease=researchRun;
  if(!research.advance(lease,ResearchCoordinator.Phase.EVALUATE)){finishWorld("Исследование отменено.");return;}
  status.setText("Research: независимое сравнение кандидата и исходной сети…");
  startEvaluationStage(ticket,lease,base64,candidate64,output,report,receipt,snapshotSha,null);
 }
 private void startEvaluationStage(long ticket,ResearchCoordinator.Lease lease,String base64,String candidate64,Path output,PpoGaeTrainer.Report report,BioLabResearchMemory.Receipt receipt,String snapshotSha,JSONObject screen){
  boolean heldout=screen!=null;
  String script="window.localpilotBioLabResearch.begin("+JSONObject.quote(base64)+","+JSONObject.quote(candidate64)+","+JSONObject.quote(lease.id())+","+JSONObject.quote(heldout?"heldout":"screen")+")";
  web.evaluateJavascript(script,result->{
   if(closed||ticket!=revision||!research.owns(lease))return;
   if(!"true".equals(result)){finishWorld("Сравнение не запущено; кандидат не активирован.");return;}
   evaluationTick(ticket,lease,0,base64,candidate64,output,report,receipt,snapshotSha,screen);
  });
 }
 private static ResearchCoordinator.Arm ecologyArm(JSONObject a)throws Exception{
  long sum=a.getLong("popTicks"),stress=a.getLong("stressPopTicks");
  int population=a.getInt("finalPopulation");double roots=a.getDouble("effectiveRoots");
  if(sum>9120L*400||stress>9120L*160||population>9120||roots>population+1e-6)
   throw new IOException("ecology bounds");
  return new ResearchCoordinator.Arm(sum,stress,population,roots);
 }
 private static List<ResearchCoordinator.Pair> ecologyPairs(JSONObject result,ResearchCoordinator.Lease lease,boolean heldout)throws Exception{
  int count=heldout?ResearchCoordinator.HELDOUT_SEEDS:ResearchCoordinator.TEST_SEEDS;
  JSONArray rows=result.getJSONArray("pairs");if(rows.length()!=count)throw new IOException("paired worlds");
  List<ResearchCoordinator.Pair> pairs=new ArrayList<>();
  for(int i=0;i<count;i++){
   JSONObject row=rows.getJSONObject(i);String seed=row.getString("seed");
   if(!seed.equals(ResearchCoordinator.seed(lease.id(),heldout,i)))throw new IOException("evaluation seed");
   pairs.add(new ResearchCoordinator.Pair(seed,ecologyArm(row.getJSONObject("baseline")),ecologyArm(row.getJSONObject("candidate"))));
  }
  return pairs;
 }
 private void evaluationTick(long ticket,ResearchCoordinator.Lease lease,int previous,String base64,String candidate64,Path output,PpoGaeTrainer.Report report,BioLabResearchMemory.Receipt receipt,String snapshotSha,JSONObject screen){
  if(closed||ticket!=revision||!research.owns(lease))return;
  web.evaluateJavascript("window.localpilotBioLabResearch.advance()",payload->{
   if(closed||ticket!=revision||!research.owns(lease))return;
   try{
    if(payload==null||payload.length()>32768)throw new IOException("evaluation payload");
    JSONObject result=new JSONObject(payload);
    boolean heldout=screen!=null;
    int count=heldout?ResearchCoordinator.HELDOUT_SEEDS:ResearchCoordinator.TEST_SEEDS;
    int total=count*ResearchCoordinator.TEST_TICKS,ticks=result.getInt("ticks");
    if(ticks<=previous||ticks>total||ticks-previous>4||result.getBoolean("autoActivate")||
       !result.getString("evaluationStage").equals(heldout?"heldout":"screen")||result.getInt("seedCount")!=count||
       result.getInt("ticksPerSeed")!=ResearchCoordinator.TEST_TICKS)throw new IOException("evaluation progress");
    status.setText("Research: "+(heldout?"8 независимых пар":"2 диагностические пары")+" · "+ticks+"/"+total+" парных тактов");
    if(!result.getBoolean("done")){
     if(ticks==total)throw new IOException("incomplete evaluation");
     web.post(()->evaluationTick(ticket,lease,ticks,base64,candidate64,output,report,receipt,snapshotSha,screen));return;
    }
    if(ticks!=total||!"LPS2_JS_REFERENCE".equals(result.getString("inference")))throw new IOException("evaluation completion");
    List<ResearchCoordinator.Pair> pairs=ecologyPairs(result,lease,heldout);
    boolean frozen=!snapshotSha.isEmpty();
    if(!result.getJSONObject("modes").getString("brain").equals(frozen?"collective_roles":"off"))throw new IOException("evaluation mode");
    ResearchCoordinator.Verdict verdict=ResearchCoordinator.evaluate(heldout?ecologyPairs(screen,lease,false):pairs);
    if(!heldout&&verdict.diagnosticPass()){
     // Freeze the stage-one evidence before the independent seed namespace is used.
     startEvaluationStage(ticket,lease,base64,candidate64,output,report,receipt,snapshotSha,new JSONObject(result.toString()));return;
    }
    ResearchCoordinator.HeldoutVerdict extended=heldout?ResearchCoordinator.evaluateHeldout(lease.id(),ecologyPairs(screen,lease,false),pairs):null;
    if(heldout&&(!screen.getJSONObject("modes").toString().equals(result.getJSONObject("modes").toString())||
      !screen.getJSONObject("config").toString().equals(result.getJSONObject("config").toString())))throw new IOException("evaluation configuration changed");
    result.put("format","LOCALPILOT_RESEARCH_RESULT2");
    if(heldout)result.put("screen",screen);
    result.put("screenPassed",verdict.diagnosticPass());result.put("heldoutExecuted",heldout);
    result.put("heldoutPassed",heldout&&extended.passed());
    result.put("heldoutReason",heldout?extended.reason():"NOT_RUN_SCREEN_REJECTED");
    if(heldout){result.put("meanPopulationGain",extended.meanPopulationGain());result.put("meanStressGain",extended.meanStressGain());result.put("positivePairs",extended.positivePairs());}
    result.put("promoted",false);
    result.put("runId",lease.id());result.put("environment",lease.environment());
    result.put("baselineSha256",report.shaBefore());result.put("candidateSha256",report.shaAfter());
    result.put("candidateFile",output.getFileName().toString());
    result.put("eligibleSteps",report.eligibleSteps());result.put("changedParameters",report.changedParameters());
    result.put("adamUpdates",report.adamUpdates());result.put("kl",report.lastApproxKl());
    result.put("diagnosticPass",verdict.diagnosticPass());result.put("reason",verdict.reason());
    if(receipt==null)throw new IOException("Missing LPBT2 receipt");
    result.put("lpbt2SessionId",receipt.sessionId());result.put("lpbt2Written",receipt.written());
    result.put("lpbt2TotalRecords",receipt.totalRecords());result.put("lpbt2PpoEligible",false);
    result.put("trainingMode",frozen?"FROZEN_COLLECTIVE_HEADS_ONLY":"FIXED_OFFSETS");
    result.put("hiddenLayersFrozen",frozen);result.put("adapterSnapshotSha256",snapshotSha);
    result.put("autoActivate",false);result.put("physicalDeviceVerified",false);
    final byte[] evidence=result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    worker.execute(()->{
     if(ticket!=revision||!research.owns(lease))return;
     boolean saved=false;
     android.util.AtomicFile store=new android.util.AtomicFile(new File(host.getFilesDir(),"biolab-research-last.json"));
     FileOutputStream stream=null;
     try{
      stream=store.startWrite();stream.write(evidence);
      final FileOutputStream staged=stream;
      saved=research.completeAndPublish(lease,()->ticket!=revision,()->{
       store.finishWrite(staged);
       if(!java.util.Arrays.equals(evidence,store.readFully()))throw new IOException("Research report readback mismatch");
      });
      if(!saved)store.failWrite(stream);
     }catch(Exception ex){if(stream!=null)store.failWrite(stream);}
     final boolean committed=saved;
     host.runOnUiThread(()->{
      if(closed||ticket!=revision)return;
      if(!committed){finishWorld("Сравнение выполнено, но отчёт не сохранён. Кандидат не активирован.");return;}
      researchRun=null;
      finishWorld("Research: "+(heldout?(extended.passed()?"8 пар: расширенный порог пройден":"8 пар: расширенный порог не пройден"):"2 пары: диагностический порог не пройден")+
       " · "+report.changedParameters()+" изменённых параметров · отчёт сохранён. Кандидат НЕ активирован.");
     });
    });
   }catch(Exception invalid){finishWorld("Сравнение отклонено; кандидат не активирован.");}
  });
 }

 private void saveCheckpoint(){
  if(!beginWorld("Сохраняю мир Микрокосма…"))return;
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
  if(researchRun!=null){research.cancel(researchRun);researchRun=null;}
  web.stopLoading();removeView(web);web.destroy();
 }
}
