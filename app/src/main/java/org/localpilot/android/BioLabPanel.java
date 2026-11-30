package org.localpilot.android;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.ConsoleMessage;
import android.util.Log;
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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;

/** Offline Microcosm panel with a tightly scoped private checkpoint bridge.
 * The only Javascript bridge can save/load LPBIOLAB1, never Android/NES input,
 * arbitrary paths, model activation or training. No network is permitted.
 * LPS2 shapes/floats are checked before simulation activation.
 */
final class BioLabPanel extends LinearLayout {
 static final int PICK_WEIGHTS=6036;
 private static final String ASSET="https://biolab.localpilot.invalid/microcosm.html";
 private static final int POLICY_BYTES=35120;
 private final Activity host;
 private final ExecutorService worker;
 private final WebView web;
 private final TextView status;
 private final Button active;
 private ValueCallback<Uri[]> chooser;
 private boolean ready,closed;
 private long revision;

 BioLabPanel(Activity host,ExecutorService worker){
  super(host);this.host=host;this.worker=worker;
  setOrientation(VERTICAL);
  status=new TextView(host);status.setTextColor(Color.WHITE);
  status.setText("Микрокосм · инициализация движка…");
  addView(status,new LayoutParams(-1,-2));
  active=new Button(host);active.setAllCaps(false);
  active.setText("Загрузить активные веса LocalPilot (LPS2)");
  active.setEnabled(false);active.setOnClickListener(v->importActive());
  addView(active,new LayoutParams(-1,-2));

  web=new WebView(host);web.setBackgroundColor(0xff10101b);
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
  settings.setDomStorageEnabled(true);
  // Fixed-path, bounded and checksum-validated checkpoint only. The packaged
  // offline HTML is the sole loaded document; all external navigation blocked.
  web.addJavascriptInterface(new BioLabNativeStore(host),"LocalPilotBioLabStore");
  web.setWebViewClient(new WebViewClient(){
   @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){return true;}
   @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
    // loadDataWithBaseURL delivers the APK document through a main-frame data URL.
    // Block data subresources and every attempted network/file/content request.
    if(request.isForMainFrame()&&"data".equals(request.getUrl().getScheme()))return null;
    return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",
      java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
   }
   @Override public void onPageFinished(WebView v,String url){
    if(closed||!ASSET.equals(url))return;
    awaitWorldReady(v,120);
   }
  });
  web.setWebChromeClient(new WebChromeClient(){
   @Override public boolean onConsoleMessage(ConsoleMessage message){
    if(message.messageLevel()==ConsoleMessage.MessageLevel.ERROR){
     // Log only the error category and location, not user-provided model or seed data.
     Log.e("LocalPilotBioLab","JavaScript error at line "+message.lineNumber());
    }
    return true;
   }
   @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> callback,
      FileChooserParams params){
    if(closed||!ready||chooser!=null){callback.onReceiveValue(null);return true;}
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
  // A stable, dedicated origin gives this one offline page durable DOM storage.
  // The document is loaded from the APK and every network request is blocked.
  try(InputStream in=host.getAssets().open("biolab/microcosm.html");
      java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream()){
   byte[] buffer=new byte[8192];
   int count;
   while((count=in.read(buffer))!=-1)bytes.write(buffer,0,count);
   web.loadDataWithBaseURL(ASSET,bytes.toString("UTF-8"),"text/html","UTF-8",ASSET);
  }catch(IOException error){status.setText("STOP: не удалось открыть Микрокосм из APK.");}
 }

 private void awaitWorldReady(WebView v,int remaining){
  // The module can initialize after onPageFinished on older Android WebViews.
  if(closed||ready)return;
  v.evaluateJavascript("document.documentElement.dataset.biolabReady === 'true'",result->{
   if(closed||ready)return;
   if("true".equals(result)){
    ready=true;active.setEnabled(true);
    status.setText("Микрокосм · Движок готов · офлайн · симуляция, не PPO-обучение.");
    return;
   }
   if(remaining>0)v.postDelayed(()->awaitWorldReady(v,remaining-1),250);
   else status.setText("STOP: вычислительное ядро Микрокосма не инициализировалось.");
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
  if(closed||!ready)return;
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
  if(ready)web.evaluateJavascript("document.dispatchEvent(new Event('localpilot-stop'));",null);
  web.onPause();
 }
 void resumeView(){if(!closed)web.onResume();}
 void stopSimulation(){++revision;cancelChooser();pauseSimulation();}
 void close(){
  if(closed)return;
  ++revision;closed=true;cancelChooser();
  web.stopLoading();removeView(web);web.destroy();
 }
}
