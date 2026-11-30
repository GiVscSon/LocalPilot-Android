package org.localpilot.android;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Actual Android WebView and native checkpoint buttons, on a clean CI fixture.
 * Activity recreation is deliberately not labelled process-death acceptance. */
final class BioLabAndroidAcceptance {
 private final Instrumentation runner;
 private volatile HarnessDashboardActivity dashboard;
 private final Application.ActivityLifecycleCallbacks callbacks=new Application.ActivityLifecycleCallbacks(){
  public void onActivityResumed(Activity a){if(a instanceof HarnessDashboardActivity)dashboard=(HarnessDashboardActivity)a;}
  public void onActivityCreated(Activity a,Bundle b){} public void onActivityStarted(Activity a){}
  public void onActivityPaused(Activity a){} public void onActivityStopped(Activity a){}
  public void onActivitySaveInstanceState(Activity a,Bundle b){} public void onActivityDestroyed(Activity a){}
 };
 BioLabAndroidAcceptance(Instrumentation runner){this.runner=runner;}
 private static void require(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 private static void await(BooleanSupplier condition,String message){
  long deadline=SystemClock.elapsedRealtime()+25000;
  while(!condition.getAsBoolean()){
   require(SystemClock.elapsedRealtime()<deadline,message);SystemClock.sleep(100);
  }
 }
 private static Button button(View root,String text){
  if(root instanceof Button b&&text.contentEquals(b.getText()))return b;
  if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
   Button b=button(group.getChildAt(i),text);if(b!=null)return b;
  }
  return null;
 }
 private static WebView web(View root){
  if(root instanceof WebView w)return w;
  if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
   WebView w=web(group.getChildAt(i));if(w!=null)return w;
  }
  return null;
 }
 private boolean enabled(String text){
  AtomicReference<Boolean> found=new AtomicReference<>(false);
  runner.runOnMainSync(()->{
   if(dashboard==null)return;
   Button b=button(dashboard.getWindow().getDecorView(),text);
   found.set(b!=null&&b.isShown()&&b.isEnabled());
  });return found.get();
 }
 private void click(String text){
  await(()->enabled(text),"Missing enabled control: "+text);
  runner.runOnMainSync(()->{
   Button b=button(dashboard.getWindow().getDecorView(),text);
   require(b!=null&&b.isShown()&&b.isEnabled()&&b.performClick(),"Click failed: "+text);
  });
 }
 private String js(String expression)throws Exception{
  CountDownLatch done=new CountDownLatch(1);AtomicReference<String> value=new AtomicReference<>();
  runner.runOnMainSync(()->{
   WebView w=web(dashboard.getWindow().getDecorView());require(w!=null&&w.isShown(),"Actual BioLab WebView missing");
   require(w.getSettings().getBlockNetworkLoads()&&!w.getSettings().getAllowFileAccess()&&!w.getSettings().getAllowContentAccess(),"Offline boundary lost");
   w.evaluateJavascript(expression,v->{value.set(v);done.countDown();});
  });
  require(done.await(20,TimeUnit.SECONDS),"WebView JS callback timeout");
  require(value.get()!=null&&!"null".equals(value.get()),"WebView returned no value");
  return value.get();
 }
 private JSONObject snapshot()throws Exception{return new JSONObject(js("window.localpilotBioLabCheckpoint.snapshot()"));}
 private long tick()throws Exception{
  String raw=js("Number(document.getElementById('tick').textContent.replace(/[^0-9]/g,''))");
  return Long.parseLong(raw);
 }
 private void enter(){
  click("Микрокосм");await(()->enabled("Сохранить мир"),"World initialization/restore not ready");
 }
 private void stopAndCheck()throws Exception{
  click("■ STOP · NES + Android");SystemClock.sleep(250);
  long t=tick();SystemClock.sleep(900);
  require(tick()==t,"STOP did not freeze real WebView ticks");
 }
 private void seed(String name)throws Exception{
  js("document.getElementById('seed').value="+JSONObject.quote(name)
    +";document.getElementById('seedForm').dispatchEvent(new Event('submit',{cancelable:true}));true");
 }
 private void brush(String tool)throws Exception{
  js("document.querySelector('[data-tool="+tool+"]').click();"
    +"document.getElementById('world').dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',cancelable:true}));true");
 }
 private int population(JSONObject state)throws Exception{
  org.json.JSONArray cells=state.getJSONObject("world").getJSONArray("cells");
  int count=0;for(int i=0;i<cells.length();i++)if(!cells.isNull(i))count++;
  return count;
 }
 private JSONObject ecology()throws Exception{
  seed("alpha");
  JSONObject initial=snapshot();int initialPopulation=population(initial);
  require(initialPopulation>0&&tick()==0,"Seeded initial world invalid");
  // Actual map keyboard controls apply a brush at the default center (60,38).
  int center=38*120+60;
  brush("food");require(snapshot().getJSONObject("world").getJSONArray("food").getDouble(center)==1,"Food tool did not change center");
  brush("stress");require(snapshot().getJSONObject("world").getJSONArray("hazard").getDouble(center)==1,"Stress tool did not change center");
  brush("clear");require(snapshot().getJSONObject("world").getJSONArray("hazard").getDouble(center)==0,"Clear stress failed");
  seed("alpha");require(initial.toString().equals(snapshot().toString()),"Same seed did not recreate exact world");
  long start=SystemClock.elapsedRealtime();
  // Step via the real UI handler, using bounded batches to avoid one long JS task.
  int firstAllStages=-1,maxPopulation=initialPopulation;
  for(int batch=0;batch<25;batch++){
   JSONObject reading=new JSONObject(js("(()=>{for(let i=0;i<20;i++)document.getElementById('step').click();"
     +"const s=window.localpilotBioLabCheckpoint.snapshot().world;"
     +"const stages=[0,0,0];for(const c of s.cells)if(c)stages[c.stage]++;"
     +"return {tick:s.time,stages,mutations:s.mutations,events:document.getElementById('events').textContent};})()"));
   int t=reading.getInt("tick");
   require(t==(batch+1)*20,"UI batch did not advance exact ticks");
   org.json.JSONArray stages=reading.getJSONArray("stages");
   int total=stages.getInt(0)+stages.getInt(1)+stages.getInt(2);
   maxPopulation=Math.max(maxPopulation,total);
   String events=reading.getString("events");
   if(events.contains("Первые клетки")&&events.contains("Первые клеточные группы")){
    firstAllStages=t;require(reading.getLong("mutations")>0,"No actual mutations");break;
   }
  }
  require(firstAllStages>0&&maxPopulation>initialPopulation,"Natural stage progression or population growth absent");
  long duration=SystemClock.elapsedRealtime()-start;
  // Changing native sections must pause the same retained WebView.
  js("document.getElementById('pause').click();true");
  click("Обзор");SystemClock.sleep(400);enter();
  long paused=tick();SystemClock.sleep(900);
  require(tick()==paused,"Leaving BioLab did not pause the world");
  return new JSONObject().put("seed","alpha").put("initialPopulation",initialPopulation)
    .put("peakSampledPopulation",maxPopulation).put("allThreeStagesObservedByTick",firstAllStages)
    .put("batchElapsedMs",duration).put("batchTicksPerSecond",firstAllStages*1000.0/Math.max(1,duration))
    .put("foodStressClear",true).put("seedReproducible",true).put("tabPause",true);
 }
 private static final String COLD_SEED="android-cold-restart-fixture";
 private static String sha(String value)throws Exception{
  byte[] bytes=java.security.MessageDigest.getInstance("SHA-256")
   .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  StringBuilder out=new StringBuilder(64);
  for(byte b:bytes)out.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
  return out.toString();
 }
 // Two independent instrumentation invocations. The host must kill the first
 // live process after receiving its receipt; an Activity recreation is not enough.
 void coldPhase(boolean prepare){
  Bundle result=new Bundle();JSONObject evidence=new JSONObject();boolean pass=false;
  File dir=runner.getTargetContext().getFilesDir();
  File slot=new File(dir,"biolab-world-v1.bin");
  File bak=new File(slot.getPath()+".bak"),temp=new File(slot.getPath()+".new");
  BioLabWorldStore store=new BioLabWorldStore(dir);
  Application app=(Application)runner.getTargetContext().getApplicationContext();
  app.registerActivityLifecycleCallbacks(callbacks);
  boolean owned=false;
  try{
   require(BuildConfig.UNIFIED_MODELLAB&&BuildConfig.HARNESS_TEST_FIXTURES,"Isolated test APK required");
   require(android.os.Build.SUPPORTED_ABIS[0].equals("x86_64"),"Isolated x86_64 required");
   if(prepare){
    require(!slot.exists()&&!bak.exists()&&!temp.exists(),"Fresh isolated BioLab slot required");
    owned=true;
   }else{
    String stored=store.load();require(stored!=null&&COLD_SEED.equals(new JSONObject(stored).getString("seed")),"Missing owned cold fixture");
    owned=true;
   }
   runner.getTargetContext().startActivity(new Intent(runner.getTargetContext(),HarnessDashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   await(()->dashboard!=null,"Harness did not resume");enter();
   if(prepare){
    seed(COLD_SEED);
    js("document.getElementById('food').value='17';document.getElementById('stress').value='89';document.getElementById('mutation').value='3';true");
    js("for(let i=0;i<12;i++)document.getElementById('step').click();true");
    JSONObject saved=snapshot();require(tick()==12,"Incorrect fixture tick");
    click("Сохранить мир");await(()->enabled("Сохранить мир"),"Native save not completed");
    String stored=store.load();require(stored!=null&&saved.toString().equals(new JSONObject(stored).toString()),"Native save differs");
    js("document.getElementById('step').click();true");
    JSONObject next=snapshot();require(tick()==13,"Incorrect next tick");
    evidence.put("result","COLD_READY_FOR_HOST_KILL").put("pid",android.os.Process.myPid())
     .put("savedTick",12).put("savedSha256",sha(saved.toString()))
     .put("nextSha256",sha(next.toString())).put("storedSha256",sha(stored));
    Bundle status=new Bundle();status.putString("biolab_cold_ready",evidence.toString());runner.sendStatus(1,status);
    // Never return a successful prepare result: host must force-stop us alive.
    SystemClock.sleep(90000);
    throw new AssertionError("Host did not force-stop live prepare process");
   }else{
    String stored=store.load();require(stored!=null,"Checkpoint missing");
    JSONObject saved=new JSONObject(stored);long expected=saved.getJSONObject("world").getLong("time");
    long actual=tick();SystemClock.sleep(1000);
    require(actual==expected&&tick()==expected,"Cold restored world not paused at saved tick");
    JSONObject restored=snapshot();require(saved.toString().equals(restored.toString()),"Cold restored world differs");
    js("document.getElementById('step').click();true");require(tick()==expected+1,"Cold continuation failed");
    evidence.put("result","COLD_RESTORE_OBSERVED").put("pid",android.os.Process.myPid())
     .put("savedTick",expected).put("savedSha256",sha(restored.toString()))
     .put("nextSha256",sha(snapshot().toString())).put("storedSha256",sha(stored))
     .put("autoRestorePaused",true).put("physicalDevice",false).put("releaseReady",false);
    pass=true;
   }
  }catch(Throwable error){try{evidence.put("result","FAIL").put("error",error.toString());}catch(Exception ignored){}}
  finally{
   app.unregisterActivityLifecycleCallbacks(callbacks);
   HarnessDashboardActivity a=dashboard;if(a!=null)runner.runOnMainSync(a::finish);
   if(owned)for(File f:new File[]{slot,bak,temp})if(f.exists()&&!f.delete())pass=false;
   result.putString("evidence_json",evidence.toString());
   runner.finish(pass?Activity.RESULT_OK:Activity.RESULT_CANCELED,result);
  }
 }
 JSONObject run()throws Exception{
  File dir=runner.getTargetContext().getFilesDir();
  File slot=new File(dir,"biolab-world-v1.bin");
  File bak=new File(slot.getPath()+".bak"),temp=new File(slot.getPath()+".new");
  require(!slot.exists()&&!bak.exists()&&!temp.exists(),"Fresh isolated BioLab slot required");
  BioLabWorldStore store=new BioLabWorldStore(dir);
  Application app=(Application)runner.getTargetContext().getApplicationContext();
  app.registerActivityLifecycleCallbacks(callbacks);
  try{
   runner.getTargetContext().startActivity(new Intent(runner.getTargetContext(),HarnessDashboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   await(()->dashboard!=null,"Harness did not resume");enter();
   require("true".equals(js("document.documentElement.dataset.biolabReady === 'true'")),"World not ready");
   JSONObject ecologyEvidence=ecology();
   seed("android-memory-fixture");
   long initial=tick();
   js("document.getElementById('step').click();true");
   require(tick()==initial+1,"Step is not exactly one tick");
   js("document.getElementById('pause').click();true");
   long deadline=SystemClock.elapsedRealtime()+15000;
   while(tick()<initial+3){require(SystemClock.elapsedRealtime()<deadline,"Live world did not advance");SystemClock.sleep(100);}
   stopAndCheck();
   js("document.getElementById('food').value='17';document.getElementById('stress').value='89';document.getElementById('mutation').value='3';true");
   JSONObject saved=snapshot();
   click("Сохранить мир");await(()->enabled("Сохранить мир"),"Native save did not complete");
   String stored=store.load();require(stored!=null,"No durable checkpoint file");
   require(saved.toString().equals(new JSONObject(stored).toString()),"Native save differs from real world");
   js("document.getElementById('step').click();true");
   require(tick()==saved.getJSONObject("world").getLong("time")+1,"World did not change after save");
   click("Восстановить мир");await(()->enabled("Сохранить мир"),"Native restore did not complete");
   require(saved.toString().equals(snapshot().toString()),"Native restore differs");
   HarnessDashboardActivity old=dashboard;
   runner.runOnMainSync(old::recreate);
   await(()->dashboard!=null&&dashboard!=old,"Dashboard recreation did not occur");
   enter();
   require(saved.toString().equals(snapshot().toString()),"Recreated Activity did not restore saved world");
   long restored=tick();
   SystemClock.sleep(900);require(tick()==restored,"Restored world unexpectedly running");
   // Corrupt only this test's private world slot, never a model or a user file.
   try(RandomAccessFile bytes=new RandomAccessFile(slot,"rw")){
    bytes.seek(bytes.length()-1);int last=bytes.read();bytes.seek(bytes.length()-1);bytes.write(last^1);
   }
   js("document.getElementById('step').click();true");
   JSONObject beforeRejected=snapshot();
   click("Восстановить мир");await(()->enabled("Сохранить мир"),"Corrupt restore did not complete");
   require(beforeRejected.toString().equals(snapshot().toString()),"Corrupt checkpoint replaced live world");
   return new JSONObject().put("result","ANDROID_BIOLAB_MEMORY_PASS")
    .put("realWebView",true).put("networkBlocked",true).put("singleStep",true)
    .put("liveTicks",true).put("globalStop",true).put("nativeSaveRestore",true)
    .put("activityRecreationRestore",true).put("corruptCheckpointRejected",true)
    .put("ecology",ecologyEvidence)
    .put("savedTick",restored).put("checkpointChars",stored.length())
    .put("processDeathVerified",false).put("physicalDevice",false).put("releaseReady",false);
  }finally{
   app.unregisterActivityLifecycleCallbacks(callbacks);
   HarnessDashboardActivity a=dashboard;if(a!=null)runner.runOnMainSync(a::finish);
   for(File f:new File[]{slot,bak,temp})if(f.exists()&&!f.delete())throw new IllegalStateException("Cannot clean isolated BioLab fixture");
  }
 }
}
