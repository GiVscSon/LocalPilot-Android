package org.localpilot.android;
import org.localpilot.shared.HubContract;
import org.localpilot.shared.ConsoleExperienceMemory;
import android.app.*;import android.os.*;import android.content.*;import android.provider.Settings;import android.widget.*;
public class MainActivity extends Activity {
 public static final String PREF="pilot";
 private TextView status,consoleExperience;private Switch automatic;private DiagnosticRequest diagnosticRequest;
 private static final int REPORT=14;
 private static final class DiagnosticRequest {
  final String session;final android.graphics.Bitmap frame;
  DiagnosticRequest(String session,android.graphics.Bitmap frame){this.session=session;this.frame=frame;}
  void close(){if(frame!=null&&!frame.isRecycled())frame.recycle();}
 }
 @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().setDecorFitsSystemWindows(false);Object retained=getLastNonConfigurationInstance();if(retained instanceof DiagnosticRequest)diagnosticRequest=(DiagnosticRequest)retained;LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(24,24,24,24);ScrollView scroll=new ScrollView(this);scroll.addView(box);scroll.setBackgroundColor(HubContract.BACKGROUND);
  // Apply the same explicit inset policy on API30+ and Android35's enforced
  // edge-to-edge windows. Padding belongs to the viewport, so scrolled controls
  // cannot first become touchable underneath Home or a display cutout.
  scroll.setOnApplyWindowInsetsListener((view,insets)->{android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());if(view.getPaddingLeft()!=safe.left||view.getPaddingTop()!=safe.top||view.getPaddingRight()!=safe.right||view.getPaddingBottom()!=safe.bottom)view.setPadding(safe.left,safe.top,safe.right,safe.bottom);return insets;});setContentView(scroll);scroll.requestApplyInsets();
  TextView title=new TextView(this);title.setText("LocalPilot Android"+(getPackageName().contains(".install10")?" Standalone":getPackageName().endsWith(".dev")?" Dev":"")+" · "+CrashDiagnostics.buildLabel(this)+"\nКонсольная ИИ-лаборатория · NES и локальные модели");title.setTextSize(24);title.setTextColor(HubContract.TEXT);box.addView(title);
  if(BuildConfig.UNIFIED_MODELLAB){
   LinearLayout allSections=new LinearLayout(this);allSections.setOrientation(LinearLayout.VERTICAL);
   allSections.setVisibility(android.view.View.GONE);
   button(box,"Рабочее окно · игра и агент",()->startActivity(new Intent(this,org.localpilot.gamelab.NesEmulatorActivity.class)
     .putExtra(org.localpilot.shared.NesModelHost.EXTRA_REAL_GAMES_ONLY,true)
     .putExtra(org.localpilot.gamelab.NesEmulatorActivity.EXTRA_FAST_MOTOR_FIXTURE,BuildConfig.HARNESS_TEST_FIXTURES&&
       getIntent().getBooleanExtra(org.localpilot.gamelab.NesEmulatorActivity.EXTRA_FAST_MOTOR_FIXTURE,false))));
   Button more=new Button(this);more.setText("Ещё");more.setContentDescription("Открыть дополнительные настройки");
   more.setOnClickListener(v->{boolean open=allSections.getVisibility()!=android.view.View.VISIBLE;
    allSections.setVisibility(open?android.view.View.VISIBLE:android.view.View.GONE);
    more.setText(open?"Свернуть":"Ещё");more.setContentDescription(open?"Скрыть дополнительные настройки":"Открыть дополнительные настройки");});
   box.addView(more);box.addView(allSections);box=allSections;
  }
  // Keep the existing GameLab route first inside the expanded section.
  // Do not require a long scroll through unrelated Android/model setup.
  button(box,"Открыть консольную лабораторию · NES / Денди",this::openGameLab);
  TextView help=new TextView(this);help.setText("1. Откройте игру и выберите её профиль: «Игра».\n2. Нажмите «Окно» и выберите приложение с игрой.\n3. Нажмите «Старт» и разрешите показ экрана.\n\nSTOP останавливает игру агента. В первый раз включите управление кнопкой ниже.");box.addView(help);
  section(box,"01 · Системное управление · дополнительные возможности");
  button(box,"Включить управление",()->startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
  button(box,"Показать панель",()->{PilotService pilot=PilotService.instance;if(pilot==null){toast(CrashDiagnostics.connectionHint(this));return;}pilot.showPanel();status.setText(CrashDiagnostics.connectionHint(this));});
  TextView panelHelp=new TextView(this);panelHelp.setText("Панель можно свернуть. STOP всегда остаётся доступным.");box.addView(panelHelp);
  section(box,"02 · Модели и обучение");
  if(BuildConfig.UNIFIED_MODELLAB) {
   // Production and test APKs share the same operational Harness workspace.
   // HARNESS_TEST_FIXTURES may enable tests, never decide whether real tools exist in the UI.
   button(box,"🎮 Harness Console · окружения, NES/Android, модели, обучение, STOP",
     ()->startActivity(new Intent(this,HarnessDashboardActivity.class)));
   button(box,"🧠 ModelLab · GGUF, загрузка моделей и анализ фото",
     ()->startActivity(new Intent(this,ModelLabActivity.class)));
  }else {
  button(box,"Локальное ИИ-ядро · MNN-Pocket (English)",()->startActivity(new Intent(this,LocalCoreActivity.class)));
  }

  button(box,"Внешние учителя · дополнительный API",()->startActivity(new Intent(this,WebLearningActivity.class)));
  automatic=new Switch(this);automatic.setText("Автоуправление выбранной игрой");automatic.setChecked(getSharedPreferences(PREF,MODE_PRIVATE).getBoolean("auto_control",true));automatic.setOnCheckedChangeListener((v,on)->{getSharedPreferences(PREF,MODE_PRIVATE).edit().putBoolean("auto_control",on).apply();if(PilotService.instance!=null)PilotService.instance.setAutomatic(on);});box.addView(automatic);
  button(box,"Выбрать игру или браузер",()->startActivity(new Intent(this,GamePickerActivity.class)));
  TextView autoHelp=new TextView(this);autoHelp.setText("Для сетки фишек: Игра → Мэтч Ворлд · обмен соседей или Фишки · удалить группу → выберите 6×6, 7×7 либо другой размер → обведите клетки → Старт. Настройки и типы фишек сохраняются. Поддерживаются различимые цветные фишки без специальных эффектов; цели уровня и усилители пока не распознаются. Для аркад другого оформления: Ещё → Настроить распознавание. Для разных игр одного браузера: Игра → Имя игры. STOP всегда останавливает ввод.");box.addView(autoHelp);
  section(box,"03 · Консольная лаборатория");
  TextView labCaption=new TextView(this);
  labCaption.setText("В Harness Console: реальные окружения NES и Android, выбранная модель, запуск, STOP, журналы и обучение. Отдельные NES-эпизоды GGUF подтверждены; NFS и универсальное зрение MNN-Pocket пока не проверены. Для каждой Android-игры нужен совместимый профиль и свежий кадр.");
  labCaption.setTextColor(HubContract.SECONDARY);box.addView(labCaption);
  consoleExperience=new TextView(this);
  consoleExperience.setTextColor(HubContract.SECONDARY);
  consoleExperience.setText("NES: проверяю общий журнал агента...");
  box.addView(consoleExperience);
  section(box,"04 · Диагностика и контроль");
  button(box,"Отчёт с кадром игры",this::beginDiagnosticReport);
  button(box,"Экспорт задержек",()->{if(PilotService.instance==null){toast("Сначала включите службу");return;}PilotService.instance.exportMetrics();startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"localpilot-latency.txt"),10);});
  LinearLayout advanced=new LinearLayout(this);advanced.setOrientation(LinearLayout.VERTICAL);
  advanced.setVisibility(android.view.View.GONE);
  button(box,"Дополнительные инструменты ▾",()->advanced.setVisibility(
    advanced.getVisibility()==android.view.View.VISIBLE?android.view.View.GONE:android.view.View.VISIBLE));
  box.addView(advanced);
  if(BuildConfig.HARNESS_TEST_FIXTURES){
  button(advanced,"Внешний GameLab · только тест Accessibility",this::openExternalGameLab);
  button(advanced,"Архив прежнего обучения · DQN симуляторов (не NES)",
    ()->startActivity(new Intent(this,TrainingActivity.class)));
  }
  button(advanced,"Включить сбор примеров",()->{if(PilotService.instance==null){toast("Сначала включите службу");return;}new AlertDialog.Builder(this).setTitle("Сохранять игровые примеры?").setMessage("В памяти приложения останутся только распознанные поля до/после и проверенное действие, без снимков. До 256 примеров / 256 КиБ. Это не обучение. При заполнении сбор выключается, игра продолжается. При ошибке записи управление остановится.").setPositiveButton("Включить",(d,w)->{if(PilotService.instance!=null)PilotService.instance.enableExamples();else toast("Служба отключена");}).setNegativeButton("Отмена",null).show();});
  button(advanced,"Выключить сбор примеров",()->{if(PilotService.instance!=null)PilotService.instance.disableExamples();});
  button(advanced,"Экспорт примеров",()->{if(PilotService.instance==null){toast("Сначала включите службу");return;}try{PilotService.instance.exportExamples();startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"localpilot-experience-v1.log"),11);}catch(java.io.IOException e){toast("Хранилище недоступно; исходник сохранён");}});
  button(advanced,"Восстановить в пустое хранилище",()->{if(PilotService.instance==null){toast("Сначала включите службу");return;}PilotService.instance.disableExamples();new AlertDialog.Builder(this).setTitle("Восстановление примеров").setMessage("Файл будет проверен полностью. Восстановление разрешено только в пустое исправное хранилище. Имеющиеся примеры не заменяются. Импорт не включает обучение или управление.").setPositiveButton("Выбрать файл",(d,w)->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("text/*").addCategory(Intent.CATEGORY_OPENABLE),12)).setNegativeButton("Отмена",null).show();});
  button(box,"Онлайн-диагностика и модели",()->startActivity(new Intent(this,OnlineDiagnosticsActivity.class)));
  button(advanced,"Экспорт диагностики сбоя",()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"localpilot-crash.txt"),13));
  button(advanced,"Экспорт журнала",this::beginAuditExport);
  button(box,"STOP и убрать панель",()->{if(PilotService.instance!=null)PilotService.instance.hidePanel();});
  status=new TextView(this);box.addView(status);
 }
 private void openGameLab(){
  // Console-first UX: no obsolete Yandex mini-game simulator launcher.
  // The ROM loader and emulator are local to the same APK.
  startActivity(new Intent(this,org.localpilot.gamelab.RetroLibraryActivity.class));
 }
 private void openExternalGameLab(){
  // Optional isolated Android target for testing real Accessibility delivery.
  final String pkg=HubContract.LAB_PACKAGE;
  Intent game=getPackageManager().getLaunchIntentForPackage(pkg);
  if(game==null){
   new AlertDialog.Builder(this).setTitle("Установите GameLab")
     .setMessage("Для проверки реального Accessibility нужен отдельный пакет Android. "+
       "Установите LocalPilot GameLab APK из той же сборки GitHub Actions, "+
       "затем откройте его этой кнопкой. Он не запрашивает системных разрешений.")
     .setPositiveButton("Понятно",null).show();
   return;
  }
  game.putExtra("pilot_package",getPackageName());
  startActivity(game);
  PilotService pilot=PilotService.instance;
  if(pilot!=null)pilot.selectInstalledTarget(pkg,"GameLab · тестовые игры");
 }
 @Override public void onResume(){super.onResume();if(automatic!=null)automatic.setChecked(getSharedPreferences(PREF,MODE_PRIVATE).getBoolean("auto_control",true));if(status!=null)status.setText(CrashDiagnostics.connectionHint(this));
  if(consoleExperience!=null){
   try{
    // The primary screen always describes actual user games, including the
    // x86 test derivative. Internal fixture evidence stays in Harness Console.
    var rows=ConsoleExperienceMemory.readGeneric(getFilesDir().toPath());
    consoleExperience.setText(rows.isEmpty()?"Нет сохранённых результатов настоящей NES-игры":
      rows.get(rows.size()-1).after()==null?"Для последней NES-игры счёт и результат не распознаны":rows.get(rows.size()-1).after().display());
   }
   catch(java.io.IOException invalid){
    consoleExperience.setText("STOP: общий журнал NES повреждён; автоматические выводы по опыту запрещены");
   }
  }
 }
 private void beginDiagnosticReport(){
  if(diagnosticRequest!=null)diagnosticRequest.close();
  PilotService pilot=PilotService.instance;android.graphics.Bitmap frame=pilot==null?null:pilot.copyDiagnosticFrame();
  String session=pilot==null?"Accessibility service disconnected; no RAM game snapshot":"";
  if(pilot!=null)session=pilot.exportDiagnosticState();
  diagnosticRequest=new DiagnosticRequest(session,frame);
  try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
    .putExtra(Intent.EXTRA_TITLE,"localpilot-diagnostic.zip"),REPORT);}
  catch(RuntimeException error){diagnosticRequest.close();diagnosticRequest=null;toast("Не удалось открыть сохранение отчёта");}
 }
 private String deviceDiagnostic(){
  StringBuilder out=new StringBuilder("LocalPilot device-v1\n");
  try{android.content.pm.PackageInfo p=getPackageManager().getPackageInfo(getPackageName(),0);out.append("Build=").append(p.versionName).append("/code").append(p.getLongVersionCode()).append(" package=").append(getPackageName());}catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
  out.append("\nmanufacturer=").append(Build.MANUFACTURER).append(" model=").append(Build.MODEL).append(" sdk=").append(Build.VERSION.SDK_INT)
    .append(" android=").append(Build.VERSION.RELEASE).append("\nabis=").append(String.join(",",Build.SUPPORTED_ABIS))
    .append(" cores=").append(Runtime.getRuntime().availableProcessors()).append(" max_heap=").append(Runtime.getRuntime().maxMemory())
    .append(" used_heap=").append(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())
    .append("\naccessibility_connected=").append(PilotService.instance!=null).append(" automatic=").append(getSharedPreferences(PREF,MODE_PRIVATE).getBoolean("auto_control",true));
  try{ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);ActivityManager.MemoryInfo memory=new ActivityManager.MemoryInfo();manager.getMemoryInfo(memory);
   out.append("\nram_total=").append(memory.totalMem).append(" ram_available=").append(memory.availMem).append(" low_memory=").append(memory.lowMemory).append(" memory_class_mb=").append(manager.getMemoryClass());
  }catch(RuntimeException e){out.append("\nRAM metadata unavailable");}
  return out.append("\nNo serial, account, API key or network identifier is collected.\n").toString();
 }
 private void finishDiagnosticReport(int result,Intent data){
  DiagnosticRequest saved=diagnosticRequest;diagnosticRequest=null;
  if(result!=RESULT_OK||data==null||data.getData()==null){if(saved!=null)saved.close();return;}
  final DiagnosticRequest snapshot=saved==null?new DiagnosticRequest("RAM snapshot unavailable after Activity/process restart",null):saved;
  final android.net.Uri uri=data.getData();final String device=deviceDiagnostic();
  new Thread(()->{
   try{
    byte[] png=null;
    if(snapshot.frame!=null){java.io.ByteArrayOutputStream image=new java.io.ByteArrayOutputStream();if(!snapshot.frame.compress(android.graphics.Bitmap.CompressFormat.PNG,100,image))throw new java.io.IOException();png=image.toByteArray();}
    byte[] report=DiagnosticBundle.create(snapshot.session,device,CrashDiagnostics.report(getApplicationContext()),png);
    try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new java.io.IOException();out.write(report);}
    final boolean included=png!=null;runOnUiThread(()->toast(included?"Отчёт и кадр игры сохранены. Можно прикрепить ZIP к чату":"Отчёт сохранён без кадра: снимка игры в памяти нет"));
   }catch(java.io.IOException|RuntimeException|OutOfMemoryError error){runOnUiThread(()->toast("Отчёт не сохранён полностью. Исходные данные игры сохранены"));}
   finally{snapshot.close();}
  },"LocalPilot-Game-Report").start();
 }
 @Override public Object onRetainNonConfigurationInstance(){return diagnosticRequest;}
 @Override protected void onDestroy(){if(!isChangingConfigurations()&&diagnosticRequest!=null){diagnosticRequest.close();diagnosticRequest=null;}super.onDestroy();}
 @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
  if(request==REPORT){finishDiagnosticReport(result,data);return;}
  if(request==9){finishAuditExport(result,data);return;}
  if(request==13){
   if(result==RESULT_OK&&data!=null&&data.getData()!=null){
    final android.net.Uri uri=data.getData();
    new Thread(()->{
     try{
      byte[] report=CrashDiagnostics.report(getApplicationContext()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
      try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new java.io.IOException();out.write(report);}
      runOnUiThread(()->toast("Диагностика сбоя сохранена"));
     }catch(java.io.IOException|RuntimeException e){runOnUiThread(()->toast("Не удалось сохранить диагностику сбоя"));}
    },"LocalPilot-Crash-Export").start();
   }return;
  }
  if((request!=10&&request!=11&&request!=12)||result!=RESULT_OK||data==null||data.getData()==null)return;
  try{
   PilotService pilot=PilotService.instance;
   if(pilot==null){toast("Служба отключена: данные RAM недоступны");return;}
   if(request==11){
    byte[] samples=pilot.exportExamples();
    try(java.io.OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out==null)throw new java.io.IOException();out.write(samples);}
    toast("Примеры экспортированы, ввод остановлен");return;
   }
   if(request==12){
    try(java.io.InputStream in=getContentResolver().openInputStream(data.getData())){
     if(in==null)throw new java.io.IOException();int count=pilot.restoreExamples(ExperienceStore.bounded(in));
     toast("Восстановлено примеров: "+count+". Сбор и ввод выключены");
    }return;
   }
   byte[] metrics=pilot.exportMetrics().getBytes(java.nio.charset.StandardCharsets.UTF_8);
   try(java.io.OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out==null)throw new java.io.IOException("Нет файла");out.write(metrics);}
   toast("Замеры экспортированы, ввод остановлен");
  }catch(java.io.IOException|RuntimeException e){toast("Операция не выполнена; исходные данные сохранены");}
 }
 private void beginAuditExport(){
  PilotService pilot=PilotService.instance;if(pilot!=null)pilot.exportDiagnosticState();
  try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"localpilot-audit.zip"),9);}
  catch(RuntimeException e){toast("Не удалось открыть сохранение журнала");}
 }
 private void finishAuditExport(int result,Intent data){
  if(result!=RESULT_OK||data==null||data.getData()==null)return;
  final android.net.Uri uri=data.getData();
  // The picker may return after process/service restart. Read existing disk logs,
  // without requiring a live service, creating a writer or truncating the source.
  new Thread(()->{
   try{
    byte[] bytes=AuditExport.snapshot(getFilesDir());
    try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new java.io.IOException("Нет файла");out.write(bytes);}
    runOnUiThread(()->toast("ZIP журнала сохранён. При отсутствии событий это явно указано внутри"));
   }catch(java.io.IOException|RuntimeException|OutOfMemoryError error){
    runOnUiThread(()->toast("Экспорт не завершён; файл назначения может быть неполным. Исходные журналы сохранены"));
   }
  },"LocalPilot-Audit-Export").start();
 }
 private void section(LinearLayout parent,String heading){
  TextView label=new TextView(this);
  label.setText(heading);label.setTextColor(HubContract.ACCENT);label.setTextSize(17);
  label.setPadding(0,20,0,8);
  parent.addView(label);
 }
 private void button(LinearLayout b,String t,Runnable r){Button x=new Button(this);x.setText(t);x.setOnClickListener(v->r.run());b.addView(x);}
 private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
}
