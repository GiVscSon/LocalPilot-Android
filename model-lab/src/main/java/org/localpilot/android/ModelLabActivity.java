package org.localpilot.android;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.localpilot.shared.NesTrial;
import org.localpilot.shared.NesFrameTransfer;
import org.localpilot.shared.ConsoleAgentContract;
import org.localpilot.shared.ConsoleExperienceMemory;
import org.localpilot.shared.HarnessDemoWorkflow;
import org.localpilot.shared.VerifiedPpoReplayStore;

/**
 * View of the Application-owned model catalog and native inference runtime.
 * Standalone test packaging uses the same ownership pattern. This screen has
 * no LocalPilot gesture authority and never becomes the NES input executor.
 */
public final class ModelLabActivity extends Activity {
 /** One shared catalog instance; panel and ModelLab use the same registry. */
 static synchronized ModelLabStore harnessStore(android.content.Context ctx){
  if(!ctx.getPackageName().startsWith("org.localpilot.android"))
   throw new IllegalStateException("Unified model catalog unavailable");
  return HarnessModelRuntime.from(ctx).store();
 }
 private boolean inUnifiedApk(){return getPackageName().startsWith("org.localpilot.android");}
 private static final int OPEN_MODEL=820,OPEN_PROJECTOR=821,OPEN_IMAGE=822;
 private ModelLabStore store;
 private EmbeddedGgufRuntime engine;
 private final ExecutorService io=Executors.newSingleThreadExecutor(task->{
  Thread t=new Thread(task,"ModelLab-Storage");t.setDaemon(true);return t;
 });
 private Spinner modelPicker,computePicker,presetPicker;
 private TextView presetStatus;
 private volatile String preferredModelId;
 private volatile boolean presetDownloadRunning,downloadCancelled;
 private TextView computeStatus;
 private final ModelLabComputePolicy compute=new ModelLabComputePolicy();
 private final List<ModelLabStore.Entry> displayed=new ArrayList<>();
 private TextView status,result,modelStatus,imageStatus,nesStatus;
 private NesTrial nesTrial;
 private String consoleAgentTicket;
 private int consoleAgentFrame,consoleAgentHash;
 private int consoleAgentTaskX=-1,consoleAgentTaskY=-1;
 // A callback from an earlier NES episode or screenshot is never displayed
 // as the result of a later one. UI-thread confined revision tracking.
 private final ModelLabResultGate revisions=new ModelLabResultGate();
 private EditText prompt,url,sha256;
 private ImageView preview;
 private Bitmap previewBitmap;
 private byte[] rgb;
 private boolean nesFrameLoaded;
 private int width,height;
 private boolean closed;

 @Override public void onCreate(Bundle saved){
  super.onCreate(saved);
  ScrollView scroll=new ScrollView(this);
  LinearLayout col=new LinearLayout(this);
  col.setOrientation(LinearLayout.VERTICAL);
  col.setPadding(24,24,24,24);
  scroll.addView(col);setContentView(scroll);
  scroll.setOnApplyWindowInsetsListener((view,insets)->{
   android.graphics.Insets bars=insets.getInsets(
     android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());
   view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
   return insets;
  });
  scroll.requestApplyInsets();
  title(col,"ModelLab · локальные нейросети");
  line(col,(inUnifiedApk()?"Встроенный ModelLab: один LocalPilot APK. ":"Независимый ModelLab. ")+
    "Анализ не выдаёт игровых жестов и не получает разрешений ActionGate. "+
    "GGUF работает локально через llama.cpp, модели скачиваются по выбору.");
  status=line(col,"Готовлю библиотеку моделей...");
  try {
   if(getApplication() instanceof ModelLabApp){
    ModelLabApp app=(ModelLabApp)getApplication();
    store=app.store();engine=app.engine();
   }else if(inUnifiedApk()){
    store=harnessStore(this);
    engine=HarnessModelRuntime.from(this).engine();
   }else throw new IllegalStateException("Unknown ModelLab Application host");
  }catch(Exception failure){
   status.setText("Ошибка локального каталога: "+failure.getMessage());return;
  }
  title(col,"NES · единый эксперимент GameLab → ModelLab");
  button(col,"Вернуться к консольным эмуляторам · NES",()->{
   if(ConsoleAgentContract.tokenValid(consoleAgentTicket)){
    cancelConsoleAgent();return; // return to the existing NES game and revoke token
   }
   try{
    final boolean embedded=inUnifiedApk();
    Intent companion=new Intent().setClassName(
      embedded?getPackageName():"org.localpilot.gamelab",
      "org.localpilot.gamelab.RetroLibraryActivity");
    // Inside the unified APK this is an ordinary child Activity. Preserve
    // Harness -> ModelLab -> GameLab -> NES so Back returns to its caller.
    // Launcher/task flags are only needed for the separate companion app.
    if(!embedded)companion.setAction(Intent.ACTION_MAIN)
      .addCategory(Intent.CATEGORY_LAUNCHER)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|
        Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    startActivity(companion);
   }catch(android.content.ActivityNotFoundException|SecurityException missing){
    status.setText(inUnifiedApk()?"Встроенный GameLab не найден: проверь целостность LocalPilot APK":
      "GameLab не установлен или недоступен.");
   }
  });
  nesStatus=line(col,"Передай эпизод из GameLab NES: кнопка → кадры → реальное изменение пикселей. "+
    "Это НЕ оценка победы, награда или доказательство причинности.");
  if(inUnifiedApk()){
   line(col,"РАБОЧАЯ ЦЕПОЧКА: GGUF выбирается в Harness → NES получает кадр → "+
     "ModelLab вычисляет BUTTON на CPU/Vulkan → тот же NES-controller исполняет шаг → "+
     "после ACK + свежего кадра и RAM фиксируется опыт. Текстовая модель не видит кадр "+
     "без подходящего mmproj. GGUF не обучается автоматически.");
   button(col,"▶ NES · 4 действия выбранной GGUF (контроль каждого шага)",()->{
    if(!assignSelectedNesModel())return;
    Intent game=new Intent().setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
      .putExtra(HarnessDemoWorkflow.EXTRA_MODE,HarnessDemoWorkflow.GGUF_PLAY_4)
      .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    try{startActivity(game);}catch(RuntimeException unavailable){
     nesStatus.setText("STOP: единый NES-runtime недоступен");
    }
   });
   button(col,"▶ NES · 16 настоящих StudentPolicy шагов → PPO кандидат",()->{
    Intent game=new Intent().setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
      .putExtra(HarnessDemoWorkflow.EXTRA_MODE,HarnessDemoWorkflow.STUDENT_TRAIN_16)
      .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    try{startActivity(game);}catch(RuntimeException unavailable){
     nesStatus.setText("STOP: невозможно открыть NES для обучения");
    }
   });
   button(col,"▶ NES · автоигра с сохранением",()->{
    startActivity(new Intent().setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
      .putExtra(HarnessDemoWorkflow.EXTRA_MODE,HarnessDemoWorkflow.STUDENT_AUTOPLAY));
   });
   button(col,"▶ NES · продолжить сохранённую автоигру",()->{
    startActivity(new Intent().setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
      .putExtra(HarnessDemoWorkflow.EXTRA_MODE,HarnessDemoWorkflow.RESUME_AUTOPLAY));
   });
   line(col,"Реальные записанные шаги: "+safeNesLedgerSummary());
  }
  button(col,"Объяснить последний NES-эпизод выбранной нейросетью",()->{
   NesTrial evidence=nesTrial;
   ModelLabStore.Entry selection=selected();
   if(evidence==null){nesStatus.setText("Сначала передай NES-эпизод из GameLab");return;}
   if(selection==null){nesStatus.setText("Выбери или импортируй GGUF-модель");return;}
   if(engine.busy()){nesStatus.setText("Сейчас выполняется другой анализ");return;}
   final long episodeRevision=revisions.nes();
   task("Проверяю модель для NES-анализа",()->{
    File weights=store.modelFile(selection);
    runOnUiThread(()->{
     if(closed||!revisions.currentNes(episodeRevision))return;
     try{
      engine.text(weights,evidence.advisoryPrompt(),selectedGpuLayers(selection),(answer,elapsed)->{
       if(!closed&&revisions.currentNes(episodeRevision))
        nesStatus.setText(evidence.summary()+"\n"+
          selection.label+" · "+elapsed+" мс\n"+answer);
      });
      nesStatus.setText("Анализирую текущий NES-эпизод...");
     }catch(Exception failure){
      if(revisions.currentNes(episodeRevision))
       nesStatus.setText("NES-анализ: "+failure.getMessage());
     }
    });
    return "Только текстовая стратегия, без доступа к игровым кнопкам";
   },false);
  });
  button(col,"GGUF · выполнить один ход выбранной моделью в тестовой NES",
    ()->proposeNesAction(false));
  if(inUnifiedApk())button(col,"Student · выполнить один ход назначенной CPU-моделью",
    ()->proposeNesAction(false,true));
  button(col,"STOP · отменить локальную генерацию",()->{
   boolean running=engine.requestCancel();
   if(ConsoleAgentContract.tokenValid(consoleAgentTicket))cancelConsoleAgent();
   if(running)
    status.setText("STOP: генерация отменяется; NES-сеанс больше не ждёт ответ модели.");
   else status.setText("STOP: активной генерации нет; ожидающий NES-запрос отозван.");
  });
  title(col,"Выбор модели");
  modelPicker=new Spinner(this);
  col.addView(modelPicker);
  modelStatus=line(col,"Одна активная модель. Остальные не загружены в RAM.");
  if(inUnifiedApk())button(col,"Назначить выбранную GGUF для NES",this::assignSelectedNesModel);
  title(col,"Проверенный каталог · модели загружаются отдельно");
  line(col,"APK не содержит тяжёлых весов. Выбери модель: ссылка указывает на "+
    "закреплённую ревизию Hugging Face, размер и SHA-256 проверяются до установки. "+
    "Для зрения автоматически загружается соответствующий mmproj. "+
    "Загруженные веса остаются в приватной памяти приложения.");
  presetPicker=new Spinner(this);
  List<String> recommended=new ArrayList<>();
  for(ModelLabPresetCatalog.Preset p:ModelLabPresetCatalog.ALL)recommended.add(p.description());
  // Keep rows readable at large Android font scales and in landscape.
  ArrayAdapter<String> presetAdapter=new ArrayAdapter<String>(this,
    android.R.layout.simple_spinner_item,recommended){
   @Override public View getDropDownView(int position,View recycled,ViewGroup parent){
    TextView text=(TextView)super.getDropDownView(position,recycled,parent);
    text.setSingleLine(false);
    text.setHorizontallyScrolling(false);
    text.setMaxLines(3);
    text.setEllipsize(null);
    int padding=Math.round(12*getContext().getResources().getDisplayMetrics().density);
    text.setPadding(padding,padding,padding,padding);
    return text;
   }
  };
  presetAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
  presetPicker.setAdapter(presetAdapter);
  presetPicker.setDropDownWidth(ViewGroup.LayoutParams.MATCH_PARENT);
  presetPicker.setSelection(0); // Pocket first; user-initiated download only.
  col.addView(presetPicker);
  presetStatus=line(col,"Ничего не загружено автоматически. Подключение нужно только для скачивания.");
  button(col,"Скачать выбранную модель по проверенной ссылке",()->{
   int index=presetPicker.getSelectedItemPosition();
   if(index<0||index>=ModelLabPresetCatalog.ALL.size())return;
   ModelLabPresetCatalog.Preset preset=ModelLabPresetCatalog.ALL.get(index);
   if(engine.busy()){presetStatus.setText("Сначала заверши анализ");return;}
   if(presetDownloadRunning){presetStatus.setText("Уже идёт загрузка модели");return;}
   presetDownloadRunning=true;
   downloadCancelled=false;
   boolean queued=task("Загружаю "+preset.label,()->{
    try{
     ModelLabStore.Entry installed=store.downloadPreset(preset,(phase,done,total)->{
      if(downloadCancelled)throw new IllegalStateException("Загрузка отменена пользователем");
      runOnUiThread(()->{
      if(!closed)presetStatus.setText(preset.label+" · "+phase+" · "+
       (total>0?((done*100)/total)+"%":done+" байт"));
     });
    });
    preferredModelId=installed.id;
    runOnUiThread(()->{
     if(!closed)presetStatus.setText("Готово · "+installed.label+
      ". SHA-256 и точный размер подтверждены, модель доступна в списке.");
    });
     return "Установлена "+installed.label;
    }finally{presetDownloadRunning=false;}
   },true);
   if(!queued)presetDownloadRunning=false;
  });
  button(col,"Отменить загрузку GGUF",()->{
   if(presetDownloadRunning){
    downloadCancelled=true;
    presetStatus.setText("Отмена запрошена; проверка при следующем блоке данных...");
   }else presetStatus.setText("Сейчас нет активной загрузки");
  });
  title(col,"Ускорение нейросети · CPU / Vulkan GPU");
  line(col,BuildConfig.VULKAN_COMPILED?"На POCO X7 Pro установлен Mali-G720. Vulkan экспериментален: "+
    "производительность и устойчивость нужно измерить. По умолчанию всегда CPU. "+
    "При тесте GPU держи ModelLab на экране: некоторые драйверы Mali "+
    "могут зависать при переходе приложения в фон.":
    "Локальная генерация и управление NES в этой сборке выполняются на CPU.");
  computePicker=new Spinner(this);
  computePicker.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,
    BuildConfig.VULKAN_COMPILED?new String[]{"CPU · надёжный режим","Vulkan GPU · 8 слоёв (эксперимент)",
      "Vulkan GPU · 16 слоёв (эксперимент)","Auto · GPU только после успешного сравнения"}:new String[]{"CPU · надёжный режим"}));
  col.addView(computePicker);
  computePicker.setSelection(0); // Explicit opt-in after every app start.
  computeStatus=line(col,BuildConfig.VULKAN_COMPILED?
    "В этом APK собран Vulkan. GPU не используется, пока не выбран пользователем.":
    "В этом APK доступен только CPU. GPU-режимы отключены.");
  button(col,"Проверить наличие Vulkan GPU",()->{
   if(engine.busy()){computeStatus.setText("Движок занят");return;}
   engine.probeGpu((answer,elapsed)->{
    if(!closed)computeStatus.setText(answer+" · "+elapsed+" мс");
   });
  }).setEnabled(BuildConfig.VULKAN_COMPILED);
  button(col,"Сравнить CPU и GPU на одинаковом английском запросе",()->{
   ModelLabStore.Entry choice=selected();
   if(choice==null){computeStatus.setText("Сначала выбери GGUF");return;}
   if(!BuildConfig.VULKAN_COMPILED){
    computeStatus.setText("Vulkan отсутствует в этом APK. Для сравнения нужна GPU-сборка.");return;
   }
   if(engine.busy()){computeStatus.setText("Движок занят");return;}
   final String fixed="Explain why empty cells matter in 2048. Reply in one English sentence.";
   computeStatus.setText("Бенчмарк CPU → GPU8, один запрос, без игровых жестов...");
   task("Проверяю модель для бенчмарка",()->{
    File model=store.modelFile(choice);
    runOnUiThread(()->{
     if(closed)return;
     try{
      engine.text(model,fixed,0,(cpuAnswer,cpuMs)->{
       if(closed)return;
       boolean validCpu=validBenchmarkText(cpuAnswer);
       compute.benchmark(choice.id,false,cpuMs,validCpu);
       if(!validCpu){
        computeStatus.setText("CPU не выдал пригодный ответ; сравнение отменено.");
        return;
       }
       try{
        computeStatus.setText("CPU "+cpuMs+" мс. Тестирую Vulkan GPU8...");
        engine.text(model,fixed,8,(gpuAnswer,gpuMs)->{
         if(closed)return;
         boolean validGpu=validBenchmarkText(gpuAnswer)&&engine.lastGpuLayers()>0;
         compute.benchmark(choice.id,true,gpuMs,validGpu);
         computeStatus.setText(compute.summary(choice.id)+
           (validGpu?" · offload инициализирован, фактическую загрузку GPU проверь на устройстве":
             " · GPU не задействован или ошибка")+
           ". Автоматический режим выберет только измеренно быстрый backend.");
        });
       }catch(RuntimeException error){
        compute.benchmark(choice.id,true,1,false);
        computeStatus.setText("GPU тест не начат: "+error.getClass().getSimpleName());
       }
      });
     }catch(RuntimeException error){
      computeStatus.setText("CPU тест не начат: "+error.getClass().getSimpleName());
     }
    });
    return "Модель проверена";
   },false);
  }).setEnabled(BuildConfig.VULKAN_COMPILED);
  button(col,"Обновить список",this::refresh);
  button(col,"Удалить выбранную импортированную модель",()->{
   ModelLabStore.Entry e=selected();
   if(e==null||e.bundled){status.setText("Предустановленную модель нельзя удалить");return;}
   if(engine.busy()){status.setText("Заверши текущий тест");return;}
   task("Удаляю модель",()->{store.remove(e);return "Модель удалена";},true);
  });

  title(col,"Добавить другие модели");
  line(col,"Поддерживаются GGUF, включая Qwen, LFM, SmolLM и совместимые архитектуры. "+
    "ONNX, MNN и TFLite требуют отдельных движков и здесь пока не запускаются. "+
    "Для моделей со зрением импортируй отдельно GGUF и совместимый mmproj.gguf.");
  sha256=new EditText(this);
  sha256.setSingleLine(true);
  sha256.setHint("Ожидаемый SHA-256, необязательно");
  col.addView(sha256);
  button(col,"Импорт GGUF из файлов",()->openFile(OPEN_MODEL,"*/*"));
  button(col,"Привязать mmproj к выбранной импортированной модели",()->{
   ModelLabStore.Entry e=selected();
   if(e==null||e.bundled){status.setText("Выбери свою импортированную модель");return;}
   openFile(OPEN_PROJECTOR,"*/*");
  });
  url=new EditText(this);
  url.setSingleLine(false);url.setMaxLines(3);
  url.setHint("https://huggingface.co/.../resolve/main/model.gguf");
  col.addView(url);
  button(col,"Скачать GGUF с Hugging Face",()->{
   String link=url.getText().toString().trim();
   String digest=sha256.getText().toString().trim();
   task("Скачиваю GGUF по HTTPS",()->{
    ModelLabStore.Entry added=store.download(link,filenameFromUrl(link),digest,null);
    return "Импортирован "+added.label+" · SHA256 "+added.modelSha;
   },true);
  });
  button(col,"Скачать mmproj по ссылке для выбранной модели",()->{
   ModelLabStore.Entry selected=selected();
   if(selected==null||selected.bundled){status.setText("Сначала выбери импортированный GGUF");return;}
   String link=url.getText().toString().trim();
   String digest=sha256.getText().toString().trim();
   task("Загружаю проектор",()->{
    ModelLabStore.Entry updated=store.download(link,"mmproj",digest,selected.id);
    return "Проектор привязан к "+updated.label;
   },true);
  });

  title(col,"Текстовый тест");
  prompt=new EditText(this);
  prompt.setText("Explain a useful strategy for keeping empty cells in the game 2048.");
  prompt.setMinLines(2);col.addView(prompt);
  result=line(col,"Ответ и задержка будут показаны здесь.");
  button(col,"Запустить локальную генерацию",()->{
   ModelLabStore.Entry e=selected();
   if(e==null||engine.busy()){result.setText("Нет модели или движок занят");return;}
   String text=prompt.getText().toString().trim();
   if(text.isBlank()||text.length()>1000){result.setText("Текст от 1 до 1000 символов");return;}
   task("Проверяю SHA-256 модели",()->{
    File model=store.modelFile(e);
    runOnUiThread(()->{
     if(closed)return;
     try{
      engine.text(model,text,selectedGpuLayers(e),(answer,elapsed)->{
       if(!closed)result.setText(e.label+" · "+elapsed+" мс\n"+answer);
      });
      result.setText("Генерация в фоне...");
     }catch(Exception error){result.setText(error.getMessage());}
    });
    return "Модель проверена, загружена одна GGUF";
   },false);
  });

  title(col,"Анализ фотографии / игрового скриншота");
  line(col,"Только вручную выбранные изображения. Для зрения нужен "+
   "мультимодальный GGUF с совместимым файлом mmproj. "+
   "Фотография не отправляется на сервер, ответ не запускает игровые действия.");
  preview=new ImageView(this);
  preview.setVisibility(View.GONE);
  preview.setAdjustViewBounds(true);
  col.addView(preview,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,360));
  imageStatus=line(col,"Изображение не выбрано");
  button(col,"Выбрать фото",()->openFile(OPEN_IMAGE,"image/*"));
  button(col,"Анализировать фото локально",()->{
   ModelLabStore.Entry e=selected();
   if(e==null||!e.vision()){
    imageStatus.setText("Выбери модель с mmproj");return;
   }
   if(rgb==null){imageStatus.setText("Сначала выбери изображение");return;}
   if(engine.busy()){imageStatus.setText("Модель занята");return;}
   final byte[] data=rgb.clone();
   final int w=width,h=height;
   final long imageRevision=revisions.image();
   final boolean sourceIsNes=nesFrameLoaded;
   task("Проверяю веса и проектор",()->{
    File model=store.modelFile(e);
    File projector=store.projectorFile(e);
    runOnUiThread(()->{
     if(closed||!revisions.currentImage(imageRevision))return;
     try{
      engine.image(model,projector,
        (sourceIsNes?
          "This is a downsized NES screenshot captured when the episode was shared. "+
          "Describe visible game objects and uncertainty. The screenshot is NOT "+
          "proof of scoring, action causality or a successful game move. ":
          "Describe the visible game objects, colors and uncertain elements."),
        data,w,h,selectedGpuLayers(e),(answer,elapsed)->{
         if(!closed&&revisions.currentImage(imageRevision))
          imageStatus.setText(e.label+" · "+elapsed+" мс\n"+answer);
        });
      imageStatus.setText("Обрабатываю выбранный RGB-кадр в фоне...");
     }catch(Exception failure){
      if(revisions.currentImage(imageRevision))
       imageStatus.setText(failure.getMessage());
     }
    });
    return "Проверка GGUF и mmproj пройдена";
   },false);
  });
  refresh();
  // Image picker and preview must exist before a received NES screenshot can
  // be decoded. onNewIntent also handles repeated exports in singleTop mode.
  receiveNesIntent(getIntent());
 }

 /** Bind the visible selection before opening NES; inference still validates files and tickets. */
 private boolean assignSelectedNesModel(){
  ModelLabStore.Entry entry=selected();
  if(entry==null){status.setText("Сначала скачай или импортируй GGUF и выбери её в списке моделей");return false;}
  if(engine.busy()){status.setText("Сначала заверши текущий запрос или нажми STOP");return false;}
  try{
   HarnessModelBinding.assign(this,entry);
   getPreferences(MODE_PRIVATE).edit().putString("selected",entry.id).apply();
   modelStatus.setText("Для NES назначена: "+entry.label+" · SHA "+entry.modelSha.substring(0,16)+
     ". При запуске проверяются веса, ответ модели и свежесть кадра.");
   return true;
  }catch(RuntimeException invalid){status.setText("STOP: назначение модели не сохранено");return false;}
 }
 /** One native GGUF runtime shared by manual/automatic NES proposals, no second agent. */
 private ModelLabStore.Entry boundForAutomaticNes(){
  if(!inUnifiedApk()||store==null)return null;
  try{return HarnessModelBinding.resolve(this,store.list());}
  catch(RuntimeException invalid){return null;}
 }
 private void proposeNesAction(boolean automatic){proposeNesAction(automatic,false);}
 private void proposeNesAction(boolean automatic,boolean studentRequested){
   final String nonce=consoleAgentTicket;
   final long revision=revisions.nes();
   final ModelLabStore.Entry selection=automatic?boundForAutomaticNes():selected();
   if(automatic&&selection==null){
    nesStatus.setText("STOP: назначь проверенную GGUF в Harness для автопрогона");
    cancelConsoleAgent();return;
   }
   if(!inUnifiedApk()||!ConsoleAgentContract.tokenValid(nonce)){
    nesStatus.setText("Сначала открой встроенную homebrew NES и нажми «ИИ-агент · получить кадр»");return;
   }
   HarnessModelBinding.Assignment bound=HarnessModelBinding.read(this);
   if(studentRequested&&(bound==null||!bound.id().startsWith("student:"))){
    nesStatus.setText("STOP: сначала назначь проверенную CPU Student в Harness");return;
   }
   if(studentRequested&&bound!=null&&bound.id().startsWith("student:")){
    if(consoleAgentTaskX<0||consoleAgentTaskY<0){
     nesStatus.setText("STOP: student не получил 6502 RAM из замороженной NES");
     cancelConsoleAgent();return;
    }
    try{
     var proposal=HomebrewStudentStore.propose(this,
       consoleAgentTaskX,consoleAgentTaskY,bound.id(),bound.sha());
     if(!ConsoleAgentContract.playable(proposal.button())){
      nesStatus.setText("STOP: student не уверен в ходе; NONE, ввод не выполнен");
      cancelConsoleAgent();return;
     }
     Intent move=new Intent(ConsoleAgentContract.MOVE)
       .setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
       .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP)
       .putExtra(ConsoleAgentContract.TOKEN,nonce)
       .putExtra(ConsoleAgentContract.BUTTON,proposal.button())
       .putExtra(ConsoleAgentContract.FRAMES,proposal.frames())
       .putExtra(ConsoleAgentContract.MODEL_ID,bound.id())
       .putExtra(ConsoleAgentContract.MODEL_SHA,bound.sha());
     startActivity(move);
     consoleAgentTicket=null;
     nesStatus.setText("STUDENT: "+proposal.button()+
       " · веса проверены · NES подтверждает действие независимо");
    }catch(Exception failure){
     nesStatus.setText("STOP: student checkpoint или решение недопустимы: "+
       failure.getClass().getSimpleName());
     cancelConsoleAgent();
    }
    return;
   }
   if(selection==null||engine.busy()){
    nesStatus.setText("STOP: GGUF-модель не готова или движок занят");
    if(automatic)cancelConsoleAgent(); // Return unused ticket to the only NES owner.
    return;
   }
   final int observedFrame=consoleAgentFrame,observedHash=consoleAgentHash;
   final byte[] pixels=rgb==null?null:rgb.clone();
   final int w=width,h=height;
   nesStatus.setText("ИИ анализирует наблюдение NES и предлагает один ограниченный ход...");
   task("Проверяю выбранный GGUF для NES",()->{
    final File weights,projector;
    try{
     weights=store.modelFile(selection);
     projector=(selection.vision()&&pixels!=null)?store.projectorFile(selection):null;
    }catch(Exception badWeights){
     runOnUiThread(()->{
      if(!closed&&nonce.equals(consoleAgentTicket)){
       nesStatus.setText("STOP: GGUF или проектор отсутствует либо повреждён");
       cancelConsoleAgent();
      }
     });
     return "STOP: не удалось проверить веса NES-агента";
    }
    final String instruction=
      "You are selecting exactly ONE controller button in a sandbox NES homebrew. "+
      "Observation frame="+observedFrame+" pixelHash="+Integer.toUnsignedString(observedHash)+". "+
      "Allowed outputs: BUTTON=A, BUTTON=B, BUTTON=UP, BUTTON=DOWN, BUTTON=LEFT, "+
      "BUTTON=RIGHT, or BUTTON=NONE. Reply with exactly ONE of these strings; "+
      "no explanation, formatting, code or additional words. "+
      "A controller gate will verify the ROM, hold the button for 16 frames and "+
      "check the next screenshot. Pixel differences are not a win or reward.";
    runOnUiThread(()->{
     if(closed||!revisions.currentNes(revision)||!nonce.equals(consoleAgentTicket))return;
     try{
      EmbeddedGgufRuntime.Result callback=(answer,elapsed)->{
       if(closed||!revisions.currentNes(revision)||!nonce.equals(consoleAgentTicket))return;
       String button=ConsoleAgentContract.parseButton(answer);
       try{
        HarnessModelExecutionLog.append(getFilesDir().toPath(),
          new HarnessModelExecutionLog.Run(selection.id,selection.modelSha,
            observedFrame,observedHash,Math.max(0,elapsed),
            button==null?"REJECTED":button,engine.lastGpuLayers()));
       }catch(java.io.IOException|IllegalArgumentException missingEvidence){
        nesStatus.setText("STOP: невозможно записать реальный вызов GGUF");
        cancelConsoleAgent();return;
       }
       if(button==null){
        nesStatus.setText("STOP: модель не выдала ровно BUTTON=... ("+elapsed+" мс)");
        cancelConsoleAgent();return;
       }
       Intent move=new Intent(ConsoleAgentContract.MOVE)
        .setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(ConsoleAgentContract.TOKEN,nonce)
        .putExtra(ConsoleAgentContract.BUTTON,button)
        .putExtra(ConsoleAgentContract.MODEL_ID,selection.id)
        .putExtra(ConsoleAgentContract.MODEL_SHA,selection.modelSha);
       try{
        startActivity(move);
        consoleAgentTicket=null; // the only requested action was sent
       }catch(RuntimeException error){
        nesStatus.setText("STOP: NES-контроллер недоступен");
        cancelConsoleAgent();
       }
      };
      // Consume only verified history for this exact model SHA. This gives
      // successive proposals context, NOT a weight update or fabricated score.
      final String prior;
      try{
       prior=ConsoleExperienceMemory.context(getFilesDir().toPath(),
         selection.id,selection.modelSha);
      }catch(java.io.IOException damaged){
       nesStatus.setText("STOP: история NES повреждена, модель не получает непроверенный опыт");
       cancelConsoleAgent();
       return;
      }
      String agentObservation=(projector!=null?
        "A real 128x120 RGB screenshot is attached. ":"TEXT-ONLY BLIND PROPOSAL: no image understanding. ")+
        instruction+" "+prior;
      engine.proposeNesButton(weights,projector,agentObservation,pixels,w,h,
        selectedGpuLayers(selection),callback);
      nesStatus.setText(projector!=null?
        "Vision GGUF анализирует NES и учитывает проверенную историю своей модели (без обучения весов)...":
        "Text GGUF выбирает пробный ход без зрения и учитывает свою историю (без обучения весов)...");
     }catch(RuntimeException failure){
      nesStatus.setText("STOP: GGUF не запущен: "+failure.getClass().getSimpleName());
      cancelConsoleAgent();
     }
    });
    return "GGUF проверен; ожидается вывод и независимая проверка NES";
   },false);
  }

 private String safeNesLedgerSummary(){
  try{
   HarnessModelExecutionLog.Summary inference=HarnessModelExecutionLog.summary(getFilesDir().toPath());
   VerifiedPpoReplayStore.Summary replay=VerifiedPpoReplayStore.summary(
     new File(getFilesDir(),"localpilot_vault").toPath());
   String shared="";
   if(getApplication() instanceof org.localpilot.shared.NesModelHost host){
    var live=host.nesModelState();shared=" · общий запрос: "+live.phase()+" / кадр "+live.frame();
   }
   return ConsoleExperienceMemory.summary(getFilesDir().toPath())+" · "+
    ConsoleExperienceMemory.goalSummary(getFilesDir().toPath())+
    " · GGUF inference: "+inference.inferenceCalls()+
    " / ответов "+inference.validReplies()+" / отказов "+inference.rejectedReplies()+
    "; последний "+inference.lastLatencyMs()+" мс, GPU-слоёв "+inference.lastGpuLayers()+
    " · PPO replay: "+replay.batches()+" серий / "+replay.steps()+" настоящих переходов · сумма подтверждённых RAM-наград "+replay.rewardSum()+
    ". PPO учится движению вправо; журнал визуальных изменений сам по себе награды не содержит."+shared;
  }catch(java.io.IOException damaged){return "STOP: общий журнал повреждён";}
 }
 private void cancelConsoleAgent(){
  String token=consoleAgentTicket;
  consoleAgentTicket=null;
  if(!inUnifiedApk()||!ConsoleAgentContract.tokenValid(token))return;
  Intent cancel=new Intent(ConsoleAgentContract.CANCEL)
    .setClassName(getPackageName(),"org.localpilot.gamelab.NesEmulatorActivity")
    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP)
    .putExtra(ConsoleAgentContract.TOKEN,token);
  try{startActivity(cancel);}
  catch(RuntimeException unavailable){
   if(nesStatus!=null)nesStatus.setText(
     "STOP: NES не открылся; токен недействителен, повторный ход не разрешён");
  }
 }
 private void receiveConsoleAgentObservation(Intent intent){
  revisions.newNes();revisions.newImage();
  consoleAgentTicket=null;nesTrial=null;
  consoleAgentTaskX=-1;consoleAgentTaskY=-1;
  rgb=null;nesFrameLoaded=false;width=height=0;
  if(preview!=null){preview.setImageDrawable(null);preview.setVisibility(View.GONE);}
  if(previewBitmap!=null){previewBitmap.recycle();previewBitmap=null;}
  if(intent==null||!inUnifiedApk())return;
  String token=intent.getStringExtra(ConsoleAgentContract.TOKEN);
  int frame=intent.getIntExtra(ConsoleAgentContract.FRAME,-1);
  int hash=intent.getIntExtra(ConsoleAgentContract.HASH,0);
  byte[] png=intent.getByteArrayExtra(NesFrameTransfer.EXTRA_PNG);
  if(!ConsoleAgentContract.tokenValid(token)||frame<15||hash==0||png==null){
   nesStatus.setText("STOP: неверное агентное наблюдение NES");return;
  }
  try{
   NesFrameTransfer.verify(png);
   Bitmap frameBitmap=BitmapFactory.decodeByteArray(png,0,png.length);
   if(frameBitmap==null||frameBitmap.getWidth()!=NesFrameTransfer.WIDTH||
      frameBitmap.getHeight()!=NesFrameTransfer.HEIGHT){
    if(frameBitmap!=null)frameBitmap.recycle();
    throw new IllegalArgumentException("Invalid NES agent PNG");
   }
   applyBitmap(frameBitmap,true);
   consoleAgentTicket=token;consoleAgentFrame=frame;consoleAgentHash=hash;
   int sx=intent.getIntExtra(ConsoleAgentContract.TASK_X,-1);
   int sy=intent.getIntExtra(ConsoleAgentContract.TASK_Y,-1);
   try{
    org.localpilot.shared.HomebrewGoalReward.distance(sx,sy);
    consoleAgentTaskX=sx;consoleAgentTaskY=sy;
   }catch(IllegalArgumentException invalid){
    consoleAgentTaskX=-1;consoleAgentTaskY=-1;
   }
   nesStatus.setText("NES наблюдение #"+frame+" получено. Выбери GGUF и нажми "+
     "«GGUF · выполнить один ход» или используй отдельно назначенную Student. STOP и TTL действуют.");
   imageStatus.setText("Только свежий PNG-кадр из встроенной NES. "+
     "Text GGUF не видит картинку; для зрения нужен mmproj. "+
     (consoleAgentTaskX>=0?"Задача CPU: ("+consoleAgentTaskX+","+
       consoleAgentTaskY+").":"CPU-наблюдение не подтверждено."));
   if(intent.getBooleanExtra(HarnessDemoWorkflow.EXTRA_AUTO_MODEL,false)){
    nesStatus.setText("Автоматический GGUF-прогон: проверяю привязку модели и SHA; "+
      "NES сам проверит результат до следующего хода.");
    final String expected=consoleAgentTicket;
    nesStatus.post(()->{
     if(!closed&&expected!=null&&expected.equals(consoleAgentTicket))
      proposeNesAction(true);
    });
   }
  }catch(RuntimeException|OutOfMemoryError invalid){
   nesStatus.setText("STOP: PNG-кадр NES не прошёл проверку");
  }
 }
 private void receiveNesIntent(Intent intent){
  if(intent!=null&&ConsoleAgentContract.OBSERVE.equals(intent.getAction())){
   receiveConsoleAgentObservation(intent);return;
  }
  if(intent==null||!NesTrial.ACTION.equals(intent.getAction()))return;
  consoleAgentTicket=null;
  // Even a malformed incoming trial invalidates old asynchronous results.
  revisions.newNes();
  revisions.newImage();
  nesTrial=null;
  rgb=null;nesFrameLoaded=false;width=0;height=0;
  if(preview!=null){preview.setImageDrawable(null);preview.setVisibility(View.GONE);}
  if(previewBitmap!=null){previewBitmap.recycle();previewBitmap=null;}
  if(imageStatus!=null)
   imageStatus.setText("Новый NES-эпизод: ожидаю кадр или выбери фото вручную.");
  try{
   String serialized=intent.getStringExtra(NesTrial.EXTRA);
   nesTrial=NesTrial.parse(serialized);
   if(nesStatus!=null)nesStatus.setText("Принят эпизод: "+nesTrial.summary()+
     "\nМожно анализировать текстовый отчёт или полученный снимок через vision GGUF. "+
     "Происхождение данных не аутентифицировано.");
   byte[] png=intent.getByteArrayExtra(NesFrameTransfer.EXTRA_PNG);
   if(png!=null&&preview!=null&&imageStatus!=null){
    try{
     NesFrameTransfer.verify(png);
     Bitmap image=BitmapFactory.decodeByteArray(png,0,png.length);
     if(image==null||image.getWidth()!=NesFrameTransfer.WIDTH||
        image.getHeight()!=NesFrameTransfer.HEIGHT){
      if(image!=null)image.recycle();
      throw new IllegalArgumentException("PNG decoder rejected NES screenshot");
     }
     applyBitmap(image,true);
     imageStatus.setText("Кадр NES при отправке эпизода: "+
       width+"×"+height+". Выбери VL-модель с mmproj и нажми «Анализировать фото». "+
       "Кадр не доказывает результат хода.");
    }catch(RuntimeException|OutOfMemoryError invalid){
     nesFrameLoaded=false;
     imageStatus.setText("Скриншот NES отклонён; текстовый отчёт доступен. "+
       invalid.getClass().getSimpleName());
    }
   }
  }catch(RuntimeException error){
   nesTrial=null;rgb=null;nesFrameLoaded=false;
   if(nesStatus!=null)nesStatus.setText("Неправильный или повреждённый NES-эпизод");
  }
 }
 @Override protected void onNewIntent(Intent next){
  super.onNewIntent(next);
  setIntent(next);
  receiveNesIntent(next);
 }
 private static String filenameFromUrl(String link){
  try{
   String path=new java.net.URI(link).getPath();
   String file=path.substring(path.lastIndexOf('/')+1);
   return file.isBlank()?"Downloaded GGUF":file;
  }catch(Exception e){return "Downloaded GGUF";}
 }
 private void openFile(int code,String mime){
  Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
  intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType(mime);
  startActivityForResult(intent,code);
 }
 private ModelLabStore.Entry selected(){
  if(modelPicker==null)return null;
  int pos=modelPicker.getSelectedItemPosition();
  return pos>=0&&pos<displayed.size()?displayed.get(pos):null;
 }
 private boolean validBenchmarkText(String answer){
  return answer!=null&&!answer.isBlank()&&
   !answer.startsWith("Ошибка локальной модели:")&&
   !answer.startsWith("Нет ответа.")&&
   !answer.startsWith("Ответ обрезан")&&
   !answer.startsWith("Ответ содержит служебные");
 }
 private int selectedGpuLayers(ModelLabStore.Entry entry){
  if(entry==null||computePicker==null)return 0;
  int position=computePicker.getSelectedItemPosition();
  if(position<0||position>=ModelLabComputePolicy.Mode.values().length)return 0;
  return compute.layers(ModelLabComputePolicy.Mode.values()[position],
    entry.id,BuildConfig.VULKAN_COMPILED);
 }
 private void refresh(){
  if(closed||modelPicker==null)return;
  ModelLabStore.Entry bound=inUnifiedApk()?
    HarnessModelBinding.resolve(this,store.list()):null;
  String selectedId=preferredModelId!=null?preferredModelId:
    selected()!=null?selected().id:bound!=null?bound.id:getPreferences(MODE_PRIVATE)
    .getString("selected","builtin:qwen35");
  preferredModelId=null;
  List<ModelLabStore.Entry> current=store.list();
  displayed.clear();displayed.addAll(current);
  List<String> labels=new ArrayList<>();
  int selection=0;
  for(int i=0;i<current.size();i++){
   ModelLabStore.Entry e=current.get(i);
   labels.add(e.description());
   if(e.id.equals(selectedId))selection=i;
  }
  if(labels.isEmpty())labels.add("Добавь GGUF из памяти или Hugging Face");
  modelPicker.setAdapter(new ArrayAdapter<>(this,
    android.R.layout.simple_spinner_dropdown_item,labels));
  if(!displayed.isEmpty())modelPicker.setSelection(selection);
  modelStatus.setText("Каталог: "+displayed.size()+" моделей; "+
    (BuildConfig.PRELOADED_MODELS?"4 предзагружены в APK":"моделей в APK нет")+
    ". Память расходует только выбранная загружаемая модель.");
  if(!displayed.isEmpty())
   getPreferences(MODE_PRIVATE).edit().putString("selected",displayed.get(selection).id).apply();
 }
 private interface Task { String run()throws Exception; }
 private boolean task(String message,Task action,boolean refresh){
  if(closed)return false;
  if(engine.busy()){status.setText("Проводится генерация. Заверши текущий тест.");return false;}
  status.setText(message+"...");
  try{
   io.execute(()->{
    String outcome;
    try{outcome=action.run();}
    catch(Exception|LinkageError failure){
     outcome="Ошибка: "+failure.getClass().getSimpleName()+
       (failure.getMessage()==null?"":": "+failure.getMessage());
    }
    String finalOutcome=outcome;
    runOnUiThread(()->{
     if(closed)return;
     status.setText(finalOutcome);
     if(refresh)refresh();
    });
   });
   return true;
  }catch(java.util.concurrent.RejectedExecutionException e){
   status.setText("Операция завершена: экран закрыт");
   return false;
  }
 }
 private void title(LinearLayout parent,String value){
  TextView v=line(parent,value);v.setTextSize(20);
 }
 private TextView line(LinearLayout parent,String value){
  TextView text=new TextView(this);
  text.setText(value);text.setTextSize(15);
  text.setPadding(0,10,0,14);parent.addView(text);return text;
 }
 private Button button(LinearLayout parent,String name,Runnable click){
  Button b=new Button(this);b.setText(name);b.setOnClickListener(v->click.run());
  parent.addView(b,new LinearLayout.LayoutParams(
    ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
  return b;
 }
 private String displayName(Uri uri){
  try(Cursor cursor=getContentResolver().query(uri,
     new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
   if(cursor!=null&&cursor.moveToFirst())return cursor.getString(0);
  }catch(Exception ignored){}
  return "Imported GGUF";
 }
 @Override protected void onActivityResult(int code,int result,Intent data){
  super.onActivityResult(code,result,data);
  if(result!=RESULT_OK||data==null||data.getData()==null)return;
  Uri uri=data.getData();
  if(code==OPEN_IMAGE){loadImage(uri);return;}
  if(code==OPEN_MODEL||code==OPEN_PROJECTOR){
   ModelLabStore.Entry target=code==OPEN_PROJECTOR?selected():null;
   if(code==OPEN_PROJECTOR&&(target==null||target.bundled)){
    status.setText("Для mmproj выбери импортированную модель");return;
   }
   String name=displayName(uri),sha=sha256.getText().toString().trim();
   task("Импортирую GGUF из файлов",()->{
    ModelLabStore.Entry entry=store.importFile(uri,name,sha,
       target==null?null:target.id);
    return "Добавлено: "+entry.label+" · SHA256 "+entry.modelSha;
   },true);
  }
 }
 private void loadImage(Uri uri){
  revisions.newImage();
  rgb=null;nesFrameLoaded=false;
  try{
   BitmapFactory.Options size=new BitmapFactory.Options();size.inJustDecodeBounds=true;
   try(InputStream in=getContentResolver().openInputStream(uri)){
    BitmapFactory.decodeStream(in,null,size);
   }
   if(size.outWidth<=0||size.outHeight<=0||size.outWidth>20000||size.outHeight>20000)
    throw new IllegalArgumentException("Неподдерживаемые размеры фото");
   int sampling=1;
   while(Math.max(size.outWidth/sampling,size.outHeight/sampling)>640)sampling*=2;
   BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=sampling;
   Bitmap decoded;
   try(InputStream in=getContentResolver().openInputStream(uri)){
    decoded=BitmapFactory.decodeStream(in,null,opts);
   }
   if(decoded==null)throw new IllegalArgumentException("Фото не декодируется");
   applyBitmap(decoded,false);
  }catch(Exception|OutOfMemoryError failure){
   rgb=null;nesFrameLoaded=false;
   imageStatus.setText("Ошибка фото: "+failure.getClass().getSimpleName());
  }
 }
 private void applyBitmap(Bitmap decoded,boolean fromNes){
   int w=decoded.getWidth(),h=decoded.getHeight();
   if(w>640||h>640){
    float ratio=Math.min(640f/w,640f/h);
    Bitmap smaller=Bitmap.createScaledBitmap(decoded,Math.max(1,(int)(w*ratio)),
      Math.max(1,(int)(h*ratio)),true);
    decoded.recycle();decoded=smaller;w=decoded.getWidth();h=decoded.getHeight();
   }
   int[] rgba=new int[w*h];decoded.getPixels(rgba,0,w,0,0,w,h);
   byte[] bytes=new byte[w*h*3];
   for(int i=0;i<rgba.length;i++){
    bytes[3*i]=(byte)((rgba[i]>>>16)&255);
    bytes[3*i+1]=(byte)((rgba[i]>>>8)&255);
    bytes[3*i+2]=(byte)(rgba[i]&255);
   }
   rgb=bytes;width=w;height=h;nesFrameLoaded=fromNes;
   if(previewBitmap!=null){preview.setImageDrawable(null);previewBitmap.recycle();}
   previewBitmap=decoded;
   preview.setImageBitmap(decoded);preview.setVisibility(View.VISIBLE);
   imageStatus.setText("RGB "+w+"×"+h+" готово. EXIF не передаётся.");
 }
 @Override protected void onDestroy(){
  closed=true;
  downloadCancelled=true;
  rgb=null;
  if(preview!=null)preview.setImageDrawable(null);
  if(previewBitmap!=null)previewBitmap.recycle();
  // Interrupt pending downloads/imports instead of letting a discarded
  // Activity continue writing multi-gigabyte GGUF files after rotation.
  io.shutdownNow();
  super.onDestroy();
 }
}
