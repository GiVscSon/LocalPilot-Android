package org.localpilot.android;
import android.accessibilityservice.*;import android.app.AlertDialog;import android.app.KeyguardManager;import android.content.*;import android.graphics.*;import android.os.*;import android.view.*;import android.view.accessibility.*;import android.widget.*;
public class PilotService extends AccessibilityService {
 public static PilotService instance;
 private ExperienceStore experience;private ArcadeLearningStore arcadeLearning;private boolean collecting;
 public void enableExamples(){stop("Сбор примеров включён; привяжите игру заново");if(experience==null){note="Хранилище недоступно; сбор выключен";update();return;}collecting=true;update();}
 public void disableExamples(){collecting=false;stop("Сбор примеров выключен");}
 public byte[] exportExamples()throws java.io.IOException{stop("Экспорт примеров: STOP");if(experience==null)throw new java.io.IOException("Хранилище недоступно");return experience.snapshot();}
 public int restoreExamples(byte[] data)throws java.io.IOException{collecting=false;stop("Восстановление: STOP");if(experience==null)throw new java.io.IOException("Хранилище недоступно; исходник сохранён");return experience.restoreEmpty(data);}
 private boolean saveExample(String profile,int[] before,int action,int[] after){if(!collecting)return true;try{if(experience==null)throw new java.io.IOException();experience.append(profile,before,action,after);return true;}catch(ExperienceStore.Full full){collecting=false;uiStats="Хранилище примеров заполнено; сбор выключен, игра продолжается";Toast.makeText(this,uiStats,Toast.LENGTH_LONG).show();update();return true;}catch(java.io.IOException|RuntimeException e){collecting=false;stop("Пример не записан: сбор и ввод остановлены. Экспортируйте данные");return false;}}
 private DiagnosticUplink diagnosticUplink;
 /** Online transport is session-only, never armed by default or by game start. */
 public void startOnlineDiagnostics(String endpoint,String token){
  if(diagnosticUplink==null)diagnosticUplink=new DiagnosticUplink();
  diagnosticUplink.start(endpoint,token,this::onlineDiagnosticSnapshot);
 }
 public void stopOnlineDiagnostics(){if(diagnosticUplink!=null)diagnosticUplink.stop();}
 public String onlineDiagnosticsStatus(){return diagnosticUplink==null?"Выключено":diagnosticUplink.status();}
 public boolean onlineDiagnosticsEnabled(){return diagnosticUplink!=null&&diagnosticUplink.enabled();}
 /** Same data as opt-in telemetry, used only after explicit confirmation. */
 public String advisoryDiagnosticSnapshot(){return onlineDiagnosticSnapshot();}
 /** Whitelist-only structured telemetry: no package, user label, ROI origin, pixels, log or free-form note. */
 private String onlineDiagnosticSnapshot(){
  try{
   org.json.JSONObject report=new org.json.JSONObject();
   report.put("schema","localpilot-telemetry-v1");
   report.put("uptime_ms",SystemClock.elapsedRealtime());
   report.put("profile",selectedProfile);
   report.put("game_active",playingGrid||playing2048||playingJumper||playingMini);
   report.put("strict_vision",strictVision);
   report.put("training",visionTraining);
   report.put("window_armed",gate.armed());
   report.put("roi_selected",visualRoi!=null&&!visualRoi.isEmpty());
   report.put("frames",captureFrames);
   report.put("reads",captureReads);
   report.put("decisions",captureDecisions);
   report.put("gestures_sent",captureSent);
   report.put("android_ack",captureCompleted);
   report.put("grid_verified",gridVerified);
   report.put("arcade_verified",arcadeVerified);
   report.put("bubble_verified",bubbleSession.verified());
   report.put("capture_busy",captureBusy);
   report.put("grid_status",gridLastStatus==null?"NONE":gridLastStatus);
   report.put("bubble_decision",bubbleDecisionReason);
   // Only allow exact known enum-like categories. Never export a STOP text
   // because it can include target names or raw Android window details.
   String stop=lastStopReason==null?"":lastStopReason;
   String stopCode="OTHER";
   for(String label:new String[]{"TARGET_BOUNDS_CHANGED","PANEL_COVERS_ROI",
      "SCREENSHOT_TIMEOUT","PARSE_REJECTED","GRID_PALETTE_IDENTITY_DRIFT",
      "ROI_CHANGED","ANDROID_SCREENSHOT_ERROR","STOP"})
    if(stop.contains(label)){stopCode=label;break;}
   report.put("last_stop_code",stopCode);
   return report.toString();
  }catch(org.json.JSONException invalid){return "{\"schema\":\"localpilot-telemetry-v1\",\"error\":\"ENCODING_FAILED\"}";}
 }
 private final StageMetrics metrics=new StageMetrics();
 private final CaptureTimingTrace captureTiming=new CaptureTimingTrace();
 public String captureTimingReport(){return captureTiming.report();}
 public String exportMetrics(){
  String bubbleReport=playingGrid&&selectedProfile==9?bubbleSession.report()+"\n"+bubbleSession.rewardReport()+" decision="+bubbleDecisionReason:lastBubbleSessionReport;
  String visual=visionV2Snapshot==null?"no_frames":visionV2Snapshot.diagnostics();
  stop("Экспорт замеров: STOP");
  return metrics.report()+"\n"+captureTiming.report()+"\n"+captureCounters()
    +"\nVISION_V2_BEFORE_STOP: "+visual
    +"\nCAPTURE_REQUEST_SOURCE: "+lastRequestedCaptureRoute+"\nLAST_STOP: "+lastStopReason+"\nCAPTURE STARTUP\n"+captureStartup.report()
    +"\n"+sceneRecovery.report()+"\nLAST_BUBBLE_SESSION\n"+bubbleReport;
 }
 private final Handler handler=new Handler(Looper.getMainLooper());private final Handler gestureHandler=new Handler(Looper.getMainLooper());private final ActionGate gate=new ActionGate();
 private final CaptureRetry captureRetry=new CaptureRetry();
 private WindowCaptureRoute.Source lastRequestedCaptureRoute=WindowCaptureRoute.Source.DISPLAY;
 private final BrowserSceneGate browserSceneGate=new BrowserSceneGate();
 private DisplayGeometry displayGeometry;
 private WindowManager wm;private LinearLayout panel,controls,miniBar;private TextView miniState;private TextView state;private Button collapseButton;private boolean panelCompact,discoveringBoard;private WindowManager.LayoutParams layout;
 private final java.util.List<Button> manualControls=new java.util.ArrayList<>();
 private final java.util.concurrent.ExecutorService visionWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
 // Accessed only by visionWorker; reuse the bounded mirror copy between jobs.
 private int[] arcadePixelBuffer;
 private int[] visionPixels(Bitmap frame){int width=frame.getWidth(),height=frame.getHeight(),count=Math.multiplyExact(width,height);if(count>CaptureResolution.MAX_PIXELS)throw new IllegalArgumentException("capture pixel bound");if(arcadePixelBuffer==null||arcadePixelBuffer.length<count)arcadePixelBuffer=new int[count];frame.getPixels(arcadePixelBuffer,0,width,0,0,width,height);return arcadePixelBuffer;}
 private java.util.concurrent.Future<?> visionTask;private long visionRequest;private boolean visionPending;
 private boolean busy=false;private int autoLeft=0;private long deadline;private int demoVerified;private String target="";private Rect armedBounds=new Rect();private int nx=50,ny=65;
 private long lastPanelRender;
 private String lastGestureContext="none";
 private String note="STOP",uiStats="",lastStopReason="Нет остановок";
 private long lastStopSessionId=-1,lastStopUptimeMs=-1,lastActiveSessionId=-1;
 private String lastBoundsRejection="none";
 private long lastBoundsRejectionEpoch=-1,lastBoundsRejectionUptimeMs=-1;
 private final WindowFocus.RebindStability rebindStability=new WindowFocus.RebindStability();
 private long rebindGeneration;private final InputPermit permit=new InputPermit();private RotatingJournal journal;private final GestureFlight gestureFlight=new GestureFlight();
 private final Color2048Reader.Session colorSession=new Color2048Reader.Session();
 // Session-scoped visual tolerance only. Never changes input authorization.
 private boolean strictVision=true;private Button strictVisionButton;
 // One-minute, read-only, cumulative appearance learning scoped to the selected
 // game/profile. No gesture may be dispatched while this session is active.
 private boolean visionTraining;private long visionTrainingUntil;private int visionTrainingFrames;
 private String visionTrainingScope="";private VisionNoveltyMemory visionMemory=new VisionNoveltyMemory();
 private GridPuzzleVision.Observation trainingPreviousGrid,gridAdaptiveCandidate;
 private int gridAdaptiveFrames,gridUnknownStreak,trainingStableGrid;
 private BubbleBoard trainingPreviousBubble;private int trainingBubbleStable;
 private float learnedBubbleLauncher=Float.NaN;
 private boolean playingMini;private int miniKind,miniAction;private long miniMoves;private int[] miniBefore;private Rect boardRoi;private View picker;private boolean playing2048=false,colored2048=false,captureBusy=false;private long moves2048;private long captureCounter,pendingCapture,lastShotTimestamp=-1;private long mergeTotal;private Board2048 before2048;private int direction2048;private AlertDialog preview,overlayDialog;
 private final Board2048StallRecovery board2048Stalls=new Board2048StallRecovery();
 private final CaptureStartup captureStartup=new CaptureStartup();
 private final SceneRecovery sceneRecovery=new SceneRecovery();
 /** Shared frame authority for MediaProjection and screenshot game sessions. */
 private final VisionV2Core visionV2=new VisionV2Core();
 private volatile VisionV2Core.Frame visionV2Snapshot;
 private static VisionV2Core.Region visionV2Region(int l,int t,int r,int b,int w,int h){
  int left=Math.max(0,Math.min(w,l)),top=Math.max(0,Math.min(h,t));
  int right=Math.max(0,Math.min(w,r)),bottom=Math.max(0,Math.min(h,b));
  return right>left&&bottom>top?new VisionV2Core.Region(left,top,right,bottom):null;
 }
 private VisionV2Core.Frame observeVisionV2(VisionV2Core.Pixels pixels,int w,int h,
     int l,int t,int r,int b,int el,int et,int er,int eb,long timestamp,long epoch,int stream){
  VisionV2Core.Region roi=visionV2Region(l,t,r,b,w,h);
  if(roi==null)throw new IllegalArgumentException("VISION_V2_ROI");
  VisionV2Core.Region excluded=visionV2Region(el,et,er,eb,w,h);
  return visionV2.observe(pixels,w,h,roi,excluded,timestamp,epoch,stream);
 }
 private final PixelBoardLocator.Stability boardSearch=new PixelBoardLocator.Stability();
 private int panelCoverRecoveryAttempts;
 private int boardReadMisses;private long boardReadGeneration;
 /** Recover at most two independently proved no-response grid gestures per visual run. */
 private int gridSoftRecoveries;
 private GameScriptCatalog gameScripts;
 /** Signed-APK script routes only. Scripts never contain executable Android code. */
 private GameScriptCatalog.Route scriptedRoute(int profile){
  if(gameScripts==null){
   try(java.io.InputStream source=getAssets().open("localpilot-game-script.lps");
       java.io.InputStreamReader reader=new java.io.InputStreamReader(source,java.nio.charset.StandardCharsets.UTF_8)){
    gameScripts=GameScriptCatalog.parse(reader);
   }catch(java.io.IOException|RuntimeException invalid){
    note="SCRIPT_INVALID: сценарий не проверен, ввод выключен";update();return null;
   }
  }
  return gameScripts.route(profile);
 }
 private boolean requireScriptController(GameScriptCatalog.Controller expected){
  GameScriptCatalog.Route route=scriptedRoute(selectedProfile);
  if(route==null||route.controller()!=expected){
   stop("SCRIPT_CONTROLLER_MISMATCH: выберите подтверждённую механику");return false;
  }
  return true;
 }
 private int gridScriptStallBudget(){
  GameScriptCatalog.Route route=gameScripts==null?null:gameScripts.route(selectedProfile);
  return route==null?0:route.softStalls();
 }
 private final WindowFocus windowFocus=new WindowFocus();
 private volatile boolean focusPaused;private boolean focusWatch;private long focusRecoveredAt,focusWatchId;
 private volatile long captureSession;
 private volatile long captureAcceptedFrames,captureSkippedFrames,captureSkippedThrottle,captureSkippedUnwanted,captureSkippedClock;
 private long captureFrames,captureReads,captureDecisions,captureSent,captureCompleted,dispatchedInputs;
 private volatile boolean playingJumper,jumperCaptureReady;
 // The legacy Jumper capture session is shared by all explicit visual arcade profiles.
 private volatile ArcadeProfile captureProfile=ArcadeProfile.ARI;
 private ArcadeObservation arcadeState,arcadeBefore,arcadeLastUsable;
 private final ArcadeController arcadeController=new ArcadeController();
 private final ArcadeFeedback arcadeFeedback=new ArcadeFeedback();
 private final JumperFeedback jumperFeedback=new JumperFeedback();
  private final JumperProgressGuard jumperProgressGuard=new JumperProgressGuard();
 private final RoundOutcome roundOutcome=new RoundOutcome();
 private long arcadeSceneGeneration;
 private boolean consentPanelDetached,panelRegistered,destroying;
 private String learningStatus="Нет сохранённых изменений в этом сеансе";
 private String learningSlot="default";
 private String modelSlot="default";
 private boolean playingGrid,gridResultVisible,gridSawAction; // Shared screenshot loop for grid and bubble puzzles.
 private final BubbleSession bubbleSession=new BubbleSession(7000,12000);
 private BubbleBoard bubbleGeometry;
 private GridPuzzleConfig gridConfig=new GridPuzzleConfig(6,6,2);
 private GridPuzzleVision.Palette gridPalette;
 private GridPuzzleGoal.Color gridGoal=GridPuzzleGoal.Color.ANY;
 private final GridPuzzleSession gridSession=new GridPuzzleSession(Build.VERSION.SDK_INT>=31?3000:4500,Build.VERSION.SDK_INT>=31?8000:9500);
 private long gridMoves,gridVerified;
 private GridOnlineLearning gridLearning=new GridOnlineLearning();
 private GridPuzzlePolicy.Decision gridPendingDecision;
 private GridPuzzle gridPendingBoard;private java.util.BitSet gridPendingSpecial;
 private String gridAvoidScope="",gridPendingScope="";
 // Bounded symbolic counts from the current grid observation; no pixels retained.
 private String gridUnknownReasons="none",gridReasonDetails="none",gridLastStatus="NONE",gridReview="Нет данных: запустите сеточную игру и дождитесь чтения поля.";
 private CustomVisionConfig customVision;private String customVisionRoiScope;
 private boolean customCalibrationPending;
 private View customCalibrationOverlay;
 private int controlMode;
 private ArcadePolicy.Decision arcadePending;
 private long arcadeLastAction,arcadePendingAt,arcadeVerified,arcadeDispatchFrameAge=-1;
 private boolean arcadeAck,arcadeRoundSeen;
 private long arcadeCaptureReadyAt;
 private volatile boolean jumperVisionPending;
 private boolean jumperConsentPending,jumperAwaitingVerification;
 private boolean jumperCalibrationPending;private long jumperLastFrameMs,jumperLastActionMs,jumperPendingActionMs;private float jumperPendingStartX;
 private JumperPolicy.Action jumperPendingAction=JumperPolicy.Action.WAIT;private JumperState jumperState;private final JumperTracking jumperTracking=new JumperTracking();
 private int jumperResponseFailures;private boolean jumperResponsePaused;
 private JumperVision.ColorProfile jumperColorProfile;private JumperCalibrationOverlay jumperCalibrationOverlay;
 private int jumperDisplayWidth,jumperDisplayHeight;private JumperFrameGeometry jumperFrameGeometry;
 private final Object jumperFrameLock=new Object();
 private final java.util.ArrayDeque<Bitmap> jumperQueuedFrames=new java.util.ArrayDeque<>();
 private Bitmap diagnosticFrame;private long diagnosticFrameAt=-1;
 private Bitmap retainedGridFrame;private long retainedGridFrameAt=-1;
 private boolean gridFrameNeeded;
 private String diagnosticFrameGeometry="No game frame retained",lastSessionReport="No recorded game session";
 private String bubbleDecisionReason="NOT_EVALUATED",lastBubbleSessionReport="No stopped Bubble session";

 private void clearRetainedGridFrame(){
  if(retainedGridFrame!=null&&!retainedGridFrame.isRecycled())retainedGridFrame.recycle();
  retainedGridFrame=null;retainedGridFrameAt=-1;gridFrameNeeded=false;
 }
 /** Hold only one validated ROI crop in RAM for explicit, opt-in export.
  * The existing DiagnosticBundle PNG limits apply before compression. */
 private void rememberGridRefusalFrame(Bitmap pixels,Rect roi,long timestamp,boolean needed){
  gridFrameNeeded=needed;
  if(!needed){clearRetainedGridFrame();return;}
  if(roi==null||roi.isEmpty()||!panelOutsideRoi(roi)
      ||!getSharedPreferences("diagnostics",MODE_PRIVATE).getBoolean("include_grid_frame",true))return;
  Bitmap copy=null;
  try{
   DiagnosticFrameSize size=new DiagnosticFrameSize(roi.width(),roi.height());
   copy=Bitmap.createBitmap(size.width,size.height,Bitmap.Config.ARGB_8888);
   new Canvas(copy).drawBitmap(pixels,roi,new Rect(0,0,size.width,size.height),new Paint(Paint.FILTER_BITMAP_FLAG));
   if(retainedGridFrame!=null&&!retainedGridFrame.isRecycled())retainedGridFrame.recycle();
   retainedGridFrame=copy;copy=null;retainedGridFrameAt=timestamp;
  }catch(RuntimeException|OutOfMemoryError ignored){/* Diagnostic retention never changes input. */}
  finally{Bitmap unused=copy;if(unused!=null)CaptureCleanup.run(()->{if(!unused.isRecycled())unused.recycle();});}
 }
 private void clearDiagnosticFrame(){if(diagnosticFrame!=null&&!diagnosticFrame.isRecycled())diagnosticFrame.recycle();diagnosticFrame=null;diagnosticFrameAt=-1;diagnosticFrameGeometry="No game frame retained";}
 /** A single RAM-only crop, sampled at most once a second while the bound game is focused. */
 private void rememberDiagnosticFrame(Bitmap frame,long timestamp){
  long now=SystemClock.elapsedRealtime();
  if(jumperCalibrationOverlay!=null||jumperCalibrationPending||now<timestamp||now-timestamp>650
    ||diagnosticFrameAt>=0&&timestamp-diagnosticFrameAt<1000||!valid(gate.offer(now)))return;
  Bitmap copy=null;
  try{
   JumperFrameGeometry g=visualGeometry(frame);
   DiagnosticFrameSize size=new DiagnosticFrameSize(g.right-g.left,g.bottom-g.top);
   copy=Bitmap.createBitmap(size.width,size.height,Bitmap.Config.ARGB_8888);
   new Canvas(copy).drawBitmap(frame,new Rect(g.left,g.top,g.right,g.bottom),new Rect(0,0,size.width,size.height),new Paint(Paint.FILTER_BITMAP_FLAG));
   if(diagnosticFrame!=null&&!diagnosticFrame.isRecycled())diagnosticFrame.recycle();
   diagnosticFrame=copy;copy=null;diagnosticFrameAt=timestamp;
   diagnosticFrameGeometry="frame_elapsed_ms="+timestamp+" source_roi="+g.left+","+g.top+","+g.right+","+g.bottom
      +" preview="+size.width+"x"+size.height
      +" screen_bounds="+armedBounds.toShortString()+" display="+jumperDisplayWidth+"x"+jumperDisplayHeight+" profile="+profileLabel();
  }catch(RuntimeException|OutOfMemoryError error){/* Reporting must not interrupt gameplay. */}
  finally{if(copy!=null&&!copy.isRecycled())copy.recycle();}
 }
 public Bitmap copyDiagnosticFrame(){try{
  if(gridFrameNeeded&&retainedGridFrame!=null&&!retainedGridFrame.isRecycled()
    &&getSharedPreferences("diagnostics",MODE_PRIVATE).getBoolean("include_grid_frame",true))
   return retainedGridFrame.copy(Bitmap.Config.ARGB_8888,false);
  return diagnosticFrame==null||diagnosticFrame.isRecycled()||SystemClock.elapsedRealtime()-diagnosticFrameAt>5000
    ?null:diagnosticFrame.copy(Bitmap.Config.ARGB_8888,false);
 }catch(RuntimeException|OutOfMemoryError error){return null;}}
 private String diagnosticState(){
  long now=SystemClock.elapsedRealtime();
  StringBuilder out=new StringBuilder("LocalPilot game-session-v1\nelapsed_ms=").append(now)
    .append("\nprofile=").append(captureProfile).append(" selected_profile=").append(profileLabel()).append(" target=").append(target).append(" bound=").append(gate.armed())
    .append("\nvisual_roi=").append(visualBounds().toShortString()).append(" manual_roi=").append(manualVisualRoi)
    .append("\nbounds=").append(armedBounds.toShortString()).append(" display=").append(jumperDisplayWidth).append('x').append(jumperDisplayHeight)
    .append("\nplaying=").append(playingJumper||playingGrid).append(" capture_ready=").append(playingGrid||jumperCaptureReady).append(" busy=").append(busy)
    .append("\nstatus=").append(note).append("\nsession_epoch=").append(gate.epoch())
    .append("\nLAST_STOP=").append(lastStopReason).append(" last_stop_session_id=").append(lastStopSessionId)
    .append(" last_stop_uptime_ms=").append(lastStopUptimeMs)
    .append("\nTARGET_BOUNDS_CHANGED_DETAIL=").append(lastBoundsRejection).append("\nlast_gesture=").append(lastGestureContext).append('\n').append(captureCounters()).append('\n').append(captureTiming.report())
    .append("\nframe_age_ms=").append(diagnosticFrameAt<0?-1:Math.max(0,now-diagnosticFrameAt)).append('\n').append(diagnosticFrameGeometry)
    .append('\n').append(gestureFlight.report(now)).append('\n').append(sceneRecovery.report())
    .append('\n').append(arcadeFeedback.report()).append('\n').append(jumperFeedback.report()).append("\nMOTION MODEL: ").append(arcadeController.model())
     .append("\nREAL GAME NEURAL: ").append(arcadeController.neuralStatus())
    .append('\n').append(roundOutcome.report()).append("\nLEARNING: ").append(learningStatus)
    .append(" scope=").append(target).append('/').append(learningSlot)
    .append(" model_context=").append(modelSlot)
    .append(" losses=").append(arcadeLearning==null||target.isEmpty()?-1:arcadeLearning.losses(target,modelSlot,captureProfile))
    .append("\nSAVED_MODEL: ").append(arcadeLearning==null||target.isEmpty()?"unavailable":arcadeLearning.get(target,modelSlot,captureProfile))
    .append("\nCUSTOM_VISION: ").append(customVision!=null).append(" control_mode=").append(controlMode);
  out.append('\n').append(gridSession.report()).append(" grid_status=").append(gridLastStatus)
    .append(" unknown_reason_cells=").append(gridReasonDetails)
    .append(" frame_needed=").append(gridFrameNeeded).append(" retained_frame_at_ms=").append(retainedGridFrameAt)
    .append(" unknown_reasons=").append(gridUnknownReasons).append(" size=").append(gridConfig.rows).append('x').append(gridConfig.cols).append(" goal_color=").append(gridGoal).append(" dispatched=").append(gridMoves).append(" visual_changes=").append(gridVerified);
  out.append('\n').append(bubbleSession.report()).append('\n').append(bubbleSession.rewardReport()).append(" decision=").append(bubbleDecisionReason);
  if(arcadeState!=null)out.append("\narcade_usable=").append(arcadeState.usable()).append(" confidence=").append(arcadeState.confidence)
    .append(" terminal=").append(arcadeState.terminal).append(" tracked=").append(arcadeState.tracked)
    .append("\nplayer=").append(diagnosticBox(arcadeState.player)).append(" control=").append(diagnosticBox(arcadeState.control))
    .append(" obstacles=").append(arcadeState.obstacles.size()).append(" vx=").append(arcadeState.vx).append(" vy=").append(arcadeState.vy);
  if(jumperState!=null)out.append("\nari_usable=").append(jumperState.usable()).append(" confidence=").append(jumperState.confidence)
    .append(" player=").append(jumperState.player!=null).append(" platforms=").append(jumperState.platforms.size()).append(" hazards=").append(jumperState.hazards.size());
  out.append("\npending_action=").append(arcadePending==null?"none":arcadePending.action).append(" action_age_ms=")
    .append(arcadePending==null?-1:Math.max(0,now-arcadePendingAt)).append(" android_ack=").append(arcadeAck)
    .append(" dispatch_frame_age_ms=").append(arcadeDispatchFrameAge).append(" verified_game_responses=").append(arcadeVerified).append(" ari_pending=").append(jumperAwaitingVerification).append(" demo_verified=").append(demoVerified).append(" demo_remaining=").append(autoLeft);
  return out.toString();
 }
 private String diagnosticBox(ArcadeObservation.Box b){return b==null?"none":b.left+","+b.top+","+b.right+","+b.bottom;}
 public String exportDiagnosticState(){
  String result="BEFORE EXPORT\n"+diagnosticState()+"\n\nLAST ACTIVE SESSION\n"+lastSessionReport+
    "\nLAST_STOP_RELATES_TO_ACTIVE_SESSION="+(lastActiveSessionId>=0&&lastActiveSessionId==lastStopSessionId)+
    " last_active_session_id="+lastActiveSessionId+" last_stop_session_id="+lastStopSessionId+
    " last_stop_uptime_ms="+lastStopUptimeMs+"\n\n"+metrics.report()+"\nCAPTURE STARTUP\n"+captureStartup.report();
  stop("Экспорт отчёта: STOP");return result;
 }

 private String targetLabel="";
 private Rect visualRoi;private boolean manualVisualRoi;private int visualWindow=-1;private String visualOwner="";private Rect visualWindowBounds=new Rect();
 private int selectedProfile; //0..3 arcade,4/5 2048,6 swap,7 group,10 straight-chain grid,11 protected-skull swap.
 private boolean browserProfileConfirmed,unsupportedGame,targetIsBrowser;
 private String confirmedProfileScope="";
 private String profileChoiceKey(String pkg){String slot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+pkg,"default");return VisualGameTarget.selectionKey(pkg,slot);}
 private String color2048PaletteKey(){if(target==null||target.isEmpty())throw new IllegalStateException("2048 game scope unavailable");return profileChoiceKey(target)+".learned_colors";}
 private boolean browserTarget(){try{return getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://localpilot.invalid")).setPackage(target),android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)!=null;}catch(RuntimeException ignored){return true;}}
 private boolean explicitWindow;
 private Rect visualBounds(){return visualRoi!=null&&armedBounds.contains(visualRoi)?new Rect(visualRoi):new Rect(armedBounds);}
 private String arcadeCalibrationGeometry(){
  Rect region=visualBounds();
  return CalibrationGeometryScope.id(armedBounds.width(),armedBounds.height(),
    region.left-armedBounds.left,region.top-armedBounds.top,
    region.right-armedBounds.left,region.bottom-armedBounds.top);
 }
 private Rect windowBounds(AccessibilityNodeInfo root){
  if(root!=null)for(AccessibilityWindowInfo w:getWindows())if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION&&w.getId()==root.getWindowId()){Rect b=new Rect();w.getBoundsInScreen(b);return b;}
  return new Rect();
 }
 private void retainVisualScope(AccessibilityNodeInfo root){
  if(!target.equals(visualOwner)||root.getWindowId()!=visualWindow||!armedBounds.equals(visualWindowBounds)){
   clearRetainedGridFrame();visionV2.reset();visionV2Snapshot=null;visualRoi=null;manualVisualRoi=false;visualOwner=target;visualWindow=root.getWindowId();visualWindowBounds=new Rect(armedBounds);
   // Never carry a screenshot or scene geometry from the previous app into a
   // newly bound game.  The next capture must establish a fresh ROI/profile.
   boardRoi=null;clearDiagnosticFrame();sceneRecovery.reset();jumperState=null;jumperTracking.reset();
   arcadeLastUsable=null;arcadeState=null;arcadeBefore=null;arcadePending=null;arcadeAck=false;
   arcadeController.reset();arcadeFeedback.reset();arcadeRoundSeen=false;
  }
 }
 private JumperFrameGeometry visualGeometry(Bitmap frame){Rect b=visualBounds();return new JumperFrameGeometry(frame.getWidth(),frame.getHeight(),jumperDisplayWidth,jumperDisplayHeight,b.left,b.top,b.right,b.bottom,true);}
 private void resolveVisualRegion(Bitmap frame){
  if(manualVisualRoi||visualRoi!=null||arcadeRoundSeen)return;
  Rect b=armedBounds;
  // A portrait application window already defines the game: road verges are not letterboxing.
  if(b.width()<=b.height()){visualRoi=new Rect(b);return;}
  JumperFrameGeometry g=new JumperFrameGeometry(frame.getWidth(),frame.getHeight(),jumperDisplayWidth,jumperDisplayHeight,b.left,b.top,b.right,b.bottom,true);
  Rect p=panelBounds();GameViewport.Box original=new GameViewport.Box(g.left,g.top,g.right,g.bottom);
  GameViewport.Box found=GameViewport.detect(frame::getPixel,original,new GameViewport.Box(g.toFrameX(p.left),g.toFrameY(p.top),g.toFrameX(p.right),g.toFrameY(p.bottom)));
  if(!found.equals(original)){
   Rect next=new Rect(Math.max(b.left,(int)Math.ceil(g.toScreenX(found.left()))),b.top,Math.min(b.right,(int)Math.floor(g.toScreenX(found.right()))),b.bottom);
   if(!next.equals(visualRoi)){visualRoi=next;sceneRecovery.reset();jumperState=null;jumperTracking.reset();arcadeState=null;}
  }
 }
 private void overlayMenu(String title,String[] labels,java.util.function.IntConsumer select){
  long menuEpoch=gate.epoch();AlertDialog d=new AlertDialog.Builder(this).setTitle(title).setItems(labels,(dialog,index)->{dialog.dismiss();if(overlayDialog==dialog)overlayDialog=null;handler.post(()->{if(menuEpoch==gate.epoch())select.accept(index);});}).setNegativeButton("Отмена",null).create();
  // Remove the menu input window before a selection can start gestures.
  overlayDialog=d;d.setOnDismissListener(dialog->{if(overlayDialog==d)overlayDialog=null;});d.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);d.getWindow().setWindowAnimations(0);d.show();
 }
 private void chooseWindow(){
  stop("Выберите окно с игрой");if(busy){note="Дождитесь завершения касания";update();return;}
  chooseWindow(gate.epoch(),SystemClock.elapsedRealtime()+2000);
 }
 private void chooseWindow(long epoch,long until){
  if(epoch!=gate.epoch()||destroying)return;
  java.util.List<String> owners=new java.util.ArrayList<>(),labels=new java.util.ArrayList<>();java.util.List<Integer> ids=new java.util.ArrayList<>();java.util.List<Rect> bounds=new java.util.ArrayList<>();
  for(AccessibilityWindowInfo w:getWindows())if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION){AccessibilityNodeInfo r=windowRoot(w);if(r==null)continue;try{
   String pkg=String.valueOf(r.getPackageName());Rect b=new Rect();w.getBoundsInScreen(b);if(b.isEmpty())continue;
   owners.add(pkg);ids.add(w.getId());bounds.add(b);labels.add(applicationLabel(pkg)+" · "+b.width()+"×"+b.height()+(w.isFocused()?" · активное":"")+"\n"+pkg);
  }finally{r.recycle();}}
  if(labels.isEmpty()){
   // Window metadata may lag a newly opened Activity, especially on Android 11.
   // Re-read only; a window still needs explicit selection and no input is armed.
   if(SystemClock.elapsedRealtime()<until){note="Ожидаю список окон Android…";update();handler.postDelayed(()->chooseWindow(epoch,until),200);return;}
   note="Нет доступных окон. Откройте игру и повторите выбор";update();return;
  }
  overlayMenu("Окно игры",labels.toArray(new String[0]),i->{explicitWindow=true;if(!owners.get(i).equals(visualOwner)||ids.get(i)!=visualWindow||!bounds.get(i).equals(visualWindowBounds)){visualRoi=null;manualVisualRoi=false;}visualOwner=owners.get(i);visualWindow=ids.get(i);visualWindowBounds=new Rect(bounds.get(i));awaitChosenWindow(owners.get(i),ids.get(i),bounds.get(i),epoch,SystemClock.elapsedRealtime()+12000);});
 }
 private void awaitChosenWindow(String pkg,int id,Rect expected,long epoch,long until){
  if(epoch!=gate.epoch())return;AccessibilityNodeInfo r=appRoot();boolean ready=false;
  try{ready=r!=null&&unlocked()&&pkg.equals(String.valueOf(r.getPackageName()))&&id==r.getWindowId()&&expected.equals(windowBounds(r));}finally{if(r!=null)r.recycle();}
  if(ready){arm();if(gate.armed()){note="Окно выбрано · "+targetLabel+". Выберите область или нажмите Старт";update();}return;}
  if(SystemClock.elapsedRealtime()>=until){note="Окно не стало активным. Коснитесь игры и выберите окно снова";update();return;}
  note="Коснитесь выбранного окна игры · ожидаю фокус";update();handler.postDelayed(()->awaitChosenWindow(pkg,id,expected,epoch,until),250);
 }
 private void chooseProfile(){
  stop("Выберите механику игры",false);
  awaitProfileWindow(gate.epoch(),SystemClock.elapsedRealtime()+2000);
 }
 private void awaitProfileWindow(long epoch,long until){
  if(epoch!=gate.epoch()||destroying)return;
  AccessibilityNodeInfo focused=appRoot();String expected=null;int window=-1;
  try{if(focused!=null&&unlocked()){expected=String.valueOf(focused.getPackageName());window=focused.getWindowId();}}
  finally{if(focused!=null)focused.recycle();}
  if(expected==null){
   if(unlocked()&&SystemClock.elapsedRealtime()<until){
    note="Ожидаю активное окно Android…";update();
    handler.postDelayed(()->awaitProfileWindow(epoch,until),150);return;
   }
   note="Сначала откройте окно игры";update();return;
  }
  chooseProfile(expected,window);
 }
 private void chooseProfile(String expectedPackage,int expectedWindow){stop("Выберите механику игры");overlayMenu("Механика · выбирайте по управлению, не по оформлению",new String[]{ArcadeProfile.ARI.label,ArcadeProfile.PADDLE.label,ArcadeProfile.TRAFFIC.label,ArcadeProfile.FLAPPY.label,"2048","Цветной2048","Мэтч Ворлд · обмен соседей","Фишки · удалить группу","Имя игры · отдельное обучение","Шипучка · обычные шары (эксперимент)","Фишки · провести прямую цепочку","Нащупай ход · обмен соседей, защита черепов"},i->{if(expectedPackage!=null){AccessibilityNodeInfo focused=appRoot();boolean same=false;try{same=focused!=null&&unlocked()&&expectedPackage.equals(String.valueOf(focused.getPackageName()))&&expectedWindow==focused.getWindowId();}finally{if(focused!=null)focused.recycle();}if(!same){stop("Окно игры изменилось · выберите игру заново",false);return;}}if(i==8){nameLearningGame();return;}unsupportedGame=false;if(selectedProfile!=i){visualRoi=null;manualVisualRoi=false;boardRoi=null;}selectedProfile=i;if(i<4)captureProfile=ArcadeProfile.values()[i];getSharedPreferences("panel",MODE_PRIVATE).edit().putInt("profile",i).apply();AccessibilityNodeInfo root=appRoot();try{if(root!=null){String pkg=String.valueOf(root.getPackageName());getSharedPreferences("game-profiles",MODE_PRIVATE).edit().putInt(profileChoiceKey(pkg),i).apply();browserProfileConfirmed=true;confirmedProfileScope=profileChoiceKey(pkg);}}finally{if(root!=null)root.recycle();}note="Выбрано: "+profileLabel()+". Другая графика: Ещё → Настроить распознавание. Затем Старт";update();if(i==9){if(bindSelectedWindow())selectVisualRegion();}else if(i>=6)configureGrid();});}
 private void nameLearningGame(){
  AccessibilityNodeInfo root=appRoot();if(root==null){note="Сначала откройте приложение с игрой";update();return;}
  final String pkg;try{pkg=String.valueOf(root.getPackageName());}finally{root.recycle();}
  EditText name=new EditText(this);name.setSingleLine(true);name.setHint("Например: игра на сайте. Пусто — основной профиль");
  String saved=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+pkg,"default");name.setText(saved.equals("default")?"":saved);
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Отдельное обучение · "+applicationLabel(pkg)).setView(name)
   .setMessage("Для разных игр в одном браузере указывайте разные имена. Перед сменой игры выберите нужное имя.")
   .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",(dialog,which)->{
    String slot=name.getText().toString().trim();if(slot.isEmpty())slot="default";
    if(slot.length()>80){note="Имя должно быть не длиннее 80 символов";update();return;}
    if(!slot.equals(saved)){visualRoi=null;manualVisualRoi=false;boardRoi=null;clearDiagnosticFrame();}
    getSharedPreferences("panel",MODE_PRIVATE).edit().putString("game_slot."+pkg,slot).apply();
    learningSlot=slot;browserProfileConfirmed=false;note="Имя игры сохранено · выберите профиль и нажмите Старт";update();
   }).create();
  overlayDialog=d;d.setOnDismissListener(dialog->{if(overlayDialog==d)overlayDialog=null;});d.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);d.show();
 }
 private String profileLabel(){if(unsupportedGame)return "Тип игры не поддерживается";return selectedProfile<4?ArcadeProfile.values()[selectedProfile].label:switch(selectedProfile){case 4->"2048";case 5->"Цветной2048";case 6->"Мэтч Ворлд · обмен";case 9->"Шипучка · обычные шары";case 10->"Фишки · прямая цепочка";case 11->"Нащупай ход · обмен";default->"Фишки · группы";};}
 private boolean bindSelectedWindow(){
  if(gate.armed()){String reason=windowRejection(null,false,true);if(reason==null)return true;stop("Выбранное окно недоступно ["+reason+"] · выберите Окно снова");return false;}
  if(explicitWindow){AccessibilityNodeInfo r=appRoot();boolean same=false;try{same=r!=null&&visualOwner.equals(String.valueOf(r.getPackageName()))&&visualWindow==r.getWindowId()&&visualWindowBounds.equals(windowBounds(r));}finally{if(r!=null)r.recycle();}
   if(!same){note="Выбранное окно изменилось. Нажмите Окно и выберите игру";update();return false;}}
  arm();return gate.armed();
 }
 private void startSelected(){
  // A NES model owner cannot be raced by a newly selected installed game.
  if(HarnessWorkspaceEngine.inspect(this).nesBusy()){
   note="STOP: NES-агент активен · завершите его перед Android-управлением";update();return;
  }
  if(!bindSelectedWindow())return;
  if(!playingJumper&&!playingGrid&&!playing2048&&!playingMini){
   int saved=getSharedPreferences("game-profiles",MODE_PRIVATE).getInt(profileChoiceKey(target),-1);
   if(unsupportedGame||VisualGameTarget.requiresProfileChoice(saved,targetIsBrowser,browserProfileConfirmed&&profileChoiceKey(target).equals(confirmedProfileScope))){chooseProfile();return;}
   if(selectedProfile!=saved){selectedProfile=saved;visualRoi=null;manualVisualRoi=false;boardRoi=null;}
  }
  GameScriptCatalog.Route script=scriptedRoute(selectedProfile);
  if(script==null){stop("SCRIPT_ROUTE_UNAVAILABLE: жесты запрещены");return;}
  // Script selects the controller; native policy and ActionGate still verify EVERY gesture.
  if(script.controller()==GameScriptCatalog.Controller.BUBBLE){startBubble();return;}
  if(script.controller().grid()){startGrid();return;}
  if(playingJumper&&(arcadeFeedback.paused()||jumperResponsePaused)&&selectedProfile<4&&ArcadeProfile.values()[selectedProfile]==captureProfile){
   if(busy){note="Дождитесь завершения касания";update();return;}
   arcadeController.reset();if(arcadeLearning!=null)arcadeController.restore(arcadeLearning.get(target,modelSlot,captureProfile));installRealGameNeural(captureProfile);arcadeFeedback.reset();jumperFeedback.reset();jumperProgressGuard.reset();arcadePending=null;arcadeBefore=null;arcadeAck=false;arcadeLastUsable=null;sceneRecovery.reset();jumperResponsePaused=false;jumperResponseFailures=0;jumperAwaitingVerification=false;
   note="Продолжаю текущий захват · проверяю свежую сцену";update();return;
  }
  if(selectedProfile>=4&&manualVisualRoi&&visualRoi!=null)boardRoi=new Rect(visualRoi);
  if(selectedProfile<4){startVisualArcade(ArcadeProfile.values()[selectedProfile]);return;}
  if(!gate.armed())arm();if(!gate.armed())return;
  if(boardRoi==null){
   if(selectedProfile==5){note="Выделите цветное поле 4×4 · обычная палитра здесь не используется";update();selectVisualRegion();}
   else startBoundDiscovery(gate.epoch());
   return;
  }
  if(selectedProfile==5)startColored2048();else start2048();
 }
 private void chooseRegion(){stop("Выберите область игры");if(!bindSelectedWindow())return;
  if(selectedProfile==9){selectVisualRegion();return;}
  if(gridSelected()){loadGridConfig();selectVisualRegion();return;}
  if(selectedProfile>=4){selectVisualRegion();return;}
  overlayMenu("Область внутри выбранного окна",new String[]{"Автоматически · убрать боковые поля","Выделить прямоугольник","Всё выбранное окно","Показать последний кадр области"},i->{
   if(i==3){showRegionPreview();return;}
   visualRoi=null;manualVisualRoi=i==2;sceneRecovery.reset();if(i==2)visualRoi=new Rect(armedBounds);
   if(i==1)selectVisualRegion();else{note="Область: "+(i==2?"всё окно":"автоматически")+" · нажмите Старт";update();}
  });
 }
 private void showRegionPreview(){
  Bitmap copy=copyDiagnosticFrame();if(copy==null){note="Нет кадра. Нажмите Старт и разрешите захват, затем откройте Область снова";update();return;}
  ImageView image=new ImageView(this);image.setImageBitmap(copy);image.setAdjustViewBounds(true);image.setMaxHeight(dp(360));
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Последний кадр · "+copy.getWidth()+"×"+copy.getHeight()).setView(image).setMessage("Здесь должна быть игра. Если видна панель или другое приложение — выберите Окно и выделите Область заново.").setPositiveButton("Закрыть",null).create();
  overlayDialog=d;d.setOnDismissListener(dialog->{if(overlayDialog==d)overlayDialog=null;image.setImageDrawable(null);if(!copy.isRecycled())copy.recycle();});d.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);d.show();
 }
 private void selectVisualRegion(){
  long epoch=gate.epoch();
  String initialRejection=windowRejection(null,false,true);if(epoch!=gate.epoch())return;
  if(initialRejection!=null){note="Сначала выберите активное окно игры";update();return;}
  Rect window=new Rect(armedBounds);compact(true);
  GameAreaOverlay overlay=new GameAreaOverlay(this,window,selectedProfile==9?1:gridSelected()?gridConfig.rows:4,selectedProfile==9?1:gridSelected()?gridConfig.cols:4,
    selectedProfile==4||selectedProfile==5||(gridSelected()&&gridConfig.rows==gridConfig.cols),
    selectedProfile==4||selectedProfile==5,new GameAreaOverlay.Listener(){
   public void selected(Rect b){if(epoch!=gate.epoch())return;View old=picker;picker=null;removeOverlay(old);compact(false);
    // Choosing geometry observes the binding; it does not authorize an action.
    // Slow window metadata must not silently discard the user's confirmed area.
    String reason=windowRejection(null,false,true);if(epoch!=gate.epoch())return;if(reason!=null){stop("Область не сохранена: окно изменилось ["+reason+"] · выберите его заново");return;}
    if(b==null||b.isEmpty()||!window.contains(b)||!armedBounds.contains(b)){stop("Область не сохранена: прямоугольник вне выбранного окна");return;}
    if((selectedProfile==4||selectedProfile==5||gridSelected()&&gridConfig.rows==gridConfig.cols)
      &&!RegionPickerGeometry.squareBoardAspect(new GameViewport.Box(b.left,b.top,b.right,b.bottom),
        gridSelected()?gridConfig.rows:4,gridSelected()?gridConfig.cols:4)){
     note="AUTO_BOARD_GEOMETRY: обведите только квадратную сетку клеток";update();return;
    }
    if((selectedProfile==4||selectedProfile==5)&&!RegionPickerGeometry.readable2048(new GameViewport.Box(b.left,b.top,b.right,b.bottom))){note="2048: область 4×4 должна иметь разницу сторон не больше 8%";update();return;}
    visualRoi=new Rect(b);manualVisualRoi=true;boardRoi=selectedProfile>=4?new Rect(b):null;if(selectedProfile==9)saveBubbleRegion(b);else if(gridSelected())saveGridRegion(b);sceneRecovery.reset();clearDiagnosticFrame();note="Область выбрана: "+b.width()+"×"+b.height()+" · нажмите Старт";update();}
   public void cancelled(){if(epoch!=gate.epoch())return;stop("Выбор области отменён");compact(false);}
  });
  WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT);lp.gravity=Gravity.TOP|Gravity.LEFT;
  try{wm.addView(overlay,lp);picker=overlay;handler.postDelayed(()->{if(picker==overlay){stop("Время выбора области истекло");compact(false);}},30000);}catch(RuntimeException error){stop("Не удалось открыть выбор области");compact(false);}
 }
 private void moreOptions(){
  stop("Дополнительные действия · STOP");
  final int[] actions={0,3,4,5,7,8,9,10,11,12,13,14,15,16};
  overlayMenu("Ещё",new String[]{"Диагностика сеанса","Выбрать установленную игру","Только чтение","Включить автоуправление","Скрыть панель","Отключить службу","Настроить распознавание","Способ управления","Вернуть стандартное распознавание","Размер сетки фишек","Приоритетный цвет фишек","Помощь по панели и играм","Неизвестные клетки","Журнал обучения"},i->{switch(actions[i]){
   case 0->showServiceDialog(new AlertDialog.Builder(this).setTitle("Последний сеанс").setMessage(lastSessionReport+"\n"+captureStartup.report()).setPositiveButton("Закрыть",null).create());
   case 3->startActivity(new Intent(this,GamePickerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));case 4->setAutomatic(false);case 5->setAutomatic(true);case 7->hidePanel();case 8->disableSelf();
   case 9->startCustomCalibration();case 10->chooseControlMode();case 11->resetCustomVision();
   case 12->configureGrid();
   case 13->chooseGridGoal();
   case 14->showPanelHelp();
   case 15->showServiceDialog(new AlertDialog.Builder(this).setTitle("Последнее чтение сетки").setMessage(gridReview).setPositiveButton("Закрыть",null).create());
   case 16->showVisionTrainingReport();
  }});
 }


 private void showPanelHelp(){
  String message="Окно — выберите окно игры. Игра — выберите её механику. Область — отметьте игровое поле, если требуется. Старт — начать выбранный режим. Ещё — настройки и диагностика; открытие останавливает игру. Свернуть — уменьшить панель. STOP — немедленно остановить ввод.\n\n"
   +"Для сетки: откройте игру → Окно → Игра → выберите механику → Область → обведите поле → Старт. Размер сетки задаётся в «Ещё». Неизвестные клетки: только наблюдение. 2048: обведите плитки 4×4; Шипучка: обведите ряды шаров до пушки. Шипучка: экспериментально только обычные шары. Прыгун Ари, Карканоид, Маркет Раш и Гошан: отдельные аркадные профили.\n\n"
   +"Для другой игры выбирайте механику по её правилам. Неподдерживаемые специальные элементы требуют отдельной проверки.";
  showServiceDialog(new AlertDialog.Builder(this).setTitle("Панель и игры").setMessage(message).setPositiveButton("Закрыть",null).create());
 }


 @Override protected void onServiceConnected(){CrashDiagnostics.phase("SERVICE_CONNECTED");instance=this;try{experience=new ExperienceStore(new java.io.File(getFilesDir(),"experience-v1.log"));}catch(java.io.IOException e){experience=null;}try{arcadeLearning=new ArcadeLearningStore(new java.io.File(getFilesDir(),"arcade-learning-v1.log"));}catch(java.io.IOException e){arcadeLearning=null;}try{journal=new RotatingJournal(new java.io.File(getFilesDir(),"audit-segments"),new java.io.File(getFilesDir(),"audit-v1.log"));}catch(java.io.IOException e){journal=null;}wm=(WindowManager)getSystemService(WINDOW_SERVICE);gate.stop();displayGeometry=readDisplayGeometry();showPanel();}
 public void showPanel(){if(destroying)return;if(panel!=null){restoreConsentPanel();compact(false);return;}selectedProfile=getSharedPreferences("panel",MODE_PRIVATE).getInt("profile",0);if(!VisualGameTarget.supportedProfile(selectedProfile))selectedProfile=0;gate.stop();consentPanelDetached=false;panelRegistered=false;panelCompact=false;controls=null;manualControls.clear();panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(8,4,8,4);panel.setBackgroundColor(0xA6202830);
  TextView header=new TextView(this);header.setText("LocalPilot · тянуть здесь");header.setTextColor(Color.WHITE);panel.addView(header);
  header.setOnTouchListener(new View.OnTouchListener(){float x,y;int ox,oy;public boolean onTouch(View v,android.view.MotionEvent e){if(layout==null)return true;if(e.getAction()==MotionEvent.ACTION_DOWN){x=e.getRawX();y=e.getRawY();ox=layout.x;oy=layout.y;return true;}if(e.getAction()==MotionEvent.ACTION_MOVE){layout.x=ox+(int)(e.getRawX()-x);layout.y=oy+(int)(e.getRawY()-y);updatePanelLayout();return true;}return true;}});
  state=new TextView(this);state.setTextColor(Color.WHITE);state.setTextSize(11);state.setMaxLines(8);panel.addView(state);
  controls=new LinearLayout(this);controls.setOrientation(LinearLayout.VERTICAL);panel.addView(controls);
  row("Окно",this::chooseWindow,"Игра",this::chooseProfile);
  row("Область",this::chooseRegion,"Старт",this::startSelected);
  row("Ещё",this::moreOptions,"Свернуть",()->compact(true));
  visionControlsRow();
  Button stopButton=new Button(this);stopButton.setText("STOP");stopButton.setOnClickListener(v->stop("STOP",false));panel.addView(stopButton,new LinearLayout.LayoutParams(-1,dp(44)));
  miniBar=new LinearLayout(this);miniBar.setOrientation(LinearLayout.HORIZONTAL);miniBar.setVisibility(View.GONE);
  miniState=new TextView(this);miniState.setTextColor(Color.WHITE);miniState.setTextSize(9);miniState.setMaxLines(2);miniBar.addView(miniState,new LinearLayout.LayoutParams(0,dp(48),1));
  Button miniStop=new Button(this);miniStop.setText("STOP");miniStop.setTextSize(10);miniStop.setPadding(0,0,0,0);miniStop.setMinWidth(0);miniStop.setOnClickListener(v->stop("STOP",false));miniBar.addView(miniStop,new LinearLayout.LayoutParams(dp(48),dp(48)));
  Button expand=new Button(this);expand.setText("Развернуть");expand.setTextSize(8);expand.setPadding(0,0,0,0);expand.setMinWidth(0);expand.setOnClickListener(v->compact(false));miniBar.addView(expand,new LinearLayout.LayoutParams(dp(56),dp(48)));
  miniState.setOnTouchListener(new View.OnTouchListener(){float sx,sy;int ox,oy;public boolean onTouch(View v,MotionEvent e){if(layout==null)return true;if(e.getAction()==MotionEvent.ACTION_DOWN){sx=e.getRawX();sy=e.getRawY();ox=layout.x;oy=layout.y;return true;}if(e.getAction()==MotionEvent.ACTION_MOVE){layout.x=ox+(int)(e.getRawX()-sx);layout.y=oy+(int)(e.getRawY()-sy);updatePanelLayout();return true;}return true;}});
  panel.addView(miniBar);
  layout=new WindowManager.LayoutParams(dp(240),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);layout.gravity=Gravity.TOP|Gravity.LEFT;layout.x=0;layout.y=80;
  panel.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol||b-t!=ob-ot)handler.post(()->{if(panel==view)updatePanelLayout();});});
  updatePanelLayout();update();
 }
 private void visionControlsRow(){
  LinearLayout line=new LinearLayout(this);
  Button train=new Button(this);train.setText("Обучение 60 с");train.setTextSize(11);
  train.setOnClickListener(v->startVisionTraining());
  line.addView(train,new LinearLayout.LayoutParams(0,dp(40),1));
  strictVisionButton=new Button(this);strictVisionButton.setTextSize(11);
  strictVisionButton.setOnClickListener(v->setStrictMode(!strictVision));
  line.addView(strictVisionButton,new LinearLayout.LayoutParams(0,dp(40),1));
  controls.addView(line);updateStrictVisionButton();
 }
 private void updateStrictVisionButton(){if(strictVisionButton!=null)strictVisionButton.setText(strictVision?"Зрение: строго":"Зрение: мягко");}
 /** Public service control for the existing native panel. STOP revokes pending gestures. */
 public void setStrictMode(boolean enabled){
  if(strictVision==enabled)return;
  stop("Режим распознавания изменён · STOP");
  strictVision=enabled;colorSession.setStrictMode(enabled);
  bubbleGeometry=null;gridPalette=null;clearDiagnosticFrame();sceneRecovery.reset();
  note=enabled?"Строгое распознавание включено":"Мягкое распознавание: только визуальные допуски; STOP и ROI обязательны";
  updateStrictVisionButton();update();
 }
 private void rebindVisionRoi(){
  stop("Перепривязка ROI · STOP");bubbleGeometry=null;gridPalette=null;
  visualRoi=null;manualVisualRoi=false;boardRoi=null;clearDiagnosticFrame();sceneRecovery.reset();
  if(!bindSelectedWindow())return;
  if(gridSelected())loadGridConfig();
  selectVisualRegion();
 }
 private String visionScope(){
  return profileChoiceKey(target)+".vision."+selectedProfile
    +(gridSelected()?"."+gridConfig.rows+"x"+gridConfig.cols:"");
 }
 private void loadVisionTraining(){
  visionTrainingScope=visionScope();
  String data=getSharedPreferences("vision-training",MODE_PRIVATE).getString(visionTrainingScope+".novel",null);
  try{visionMemory=data==null?new VisionNoveltyMemory():VisionNoveltyMemory.decode(data);}
  catch(IllegalArgumentException invalid){visionMemory=new VisionNoveltyMemory();}
  learnedBubbleLauncher=Float.NaN;
  if(selectedProfile==9){
   float value=getSharedPreferences("vision-training",MODE_PRIVATE).getFloat(visionTrainingScope+".launcher",Float.NaN);
   if(Float.isFinite(value)&&value>=.35f&&value<=.65f)learnedBubbleLauncher=value;
  }
 }
 private void persistVisionTraining(){
  if(visionTrainingScope.isEmpty())return;
  getSharedPreferences("vision-training",MODE_PRIVATE).edit()
    .putString(visionTrainingScope+".novel",visionMemory.encode()).apply();
 }
 private void observeNovelAppearance(Bitmap image,Rect roi,float cx,float cy,long frameAt){
  if(roi==null||roi.isEmpty())return;
  int x=Math.max(roi.left+2,Math.min(roi.right-3,Math.round(roi.left+roi.width()*cx)));
  int y=Math.max(roi.top+3,Math.min(roi.bottom-4,Math.round(roi.top+roi.height()*cy)));
  if(x<0||y<0||x>=image.getWidth()||y>=image.getHeight())return;
  int[] visual=VisionNoveltyMemory.appearance(image.getPixel(x,y),image.getPixel(x,y-2),image.getPixel(x,y+2));
  visionMemory.observe(visual[0],visual[1],frameAt);
 }
 private void showVisionTrainingReport(){
  stop("Журнал обучения · STOP");
  if(target.isEmpty()){note="Сначала выберите окно и профиль игры";update();return;}
  loadVisionTraining();
  showServiceDialog(new AlertDialog.Builder(this).setTitle("Обучение · "+profileLabel())
   .setMessage("Накоплено форм: "+visionMemory.size()+"\nПовторяются в кадрах: "+visionMemory.stableCount()
   +"\nШипучка · обученная позиция пушки: "+(Float.isFinite(learnedBubbleLauncher)?Math.round(learnedBubbleLauncher*100)+"%":"не подтверждена")
   +"\nСохранённые формы помогают повторно узнавать объекты. Неизвестному объекту нельзя автоматически назначать номинал или безопасность.")
   .setPositiveButton("Закрыть",null).create());
 }
 /** Start ONLY after game+ROI have been selected; observation grants no input. */
 public void startVisionTraining(){
  if(busy||captureBusy||visionTraining){note="Завершите текущий жест/режим";update();return;}
  stop("Подготовка обучения · STOP");
  if(!bindSelectedWindow())return;
  if(selectedProfile>=4&&(visualRoi==null||!armedBounds.contains(visualRoi)||visualRoi.isEmpty())){
   note="Обучение: сначала выберите Область для "+profileLabel();update();return;
  }
  if(selectedProfile>=4&&selectedProfile<=5&&!RegionPickerGeometry.readable2048(
      new GameViewport.Box(visualRoi.left,visualRoi.top,visualRoi.right,visualRoi.bottom))){
   note="Обучение 2048: выделите квадрат 4×4";update();return;
  }
  if(unsupportedGame||selectedProfile==8){note="Для обучения выберите поддерживаемую механику игры";update();return;}
  if(gridSelected()){
   loadGridConfig();
   String savedPalette=getSharedPreferences("grid-puzzle",MODE_PRIVATE).getString(gridKey()+".palette",null);
   gridPalette=null;
   if(savedPalette!=null)try{gridPalette=GridPuzzleVision.Palette.decode(savedPalette);}
    catch(IllegalArgumentException ignored){gridPalette=null;}
  }
  loadVisionTraining();
  visionTraining=true;visionTrainingFrames=0;trainingPreviousGrid=null;trainingStableGrid=0;
  trainingPreviousBubble=null;trainingBubbleStable=0;
  visionTrainingUntil=SystemClock.elapsedRealtime()+60_000;
  permit.revoke(); // Never dispatch learning gestures.
  long epoch=gate.epoch();
  if(selectedProfile<4){
   startVisualArcade(ArcadeProfile.values()[selectedProfile]);
   if(!playingJumper){visionTraining=false;return;}
  }else{
   boardRoi=new Rect(visualRoi);playingGrid=selectedProfile==9||gridSelected();
   playing2048=selectedProfile==4||selectedProfile==5;
   compact(true);
   afterPanelLayout(()->{
    if(!visionTraining||epoch!=gate.epoch())return;
    if(!movePanelAway(boardRoi)){stop("Обучение: панель перекрывает поле");return;}
    afterPanelLayout(()->{if(visionTraining&&epoch==gate.epoch()&&panelOutsideRoi(boardRoi))trainingBoardFrame(epoch);
      else if(visionTraining&&epoch==gate.epoch())stop("Обучение: панель закрывает ROI");});
   });
  }
  handler.postDelayed(()->{
   if(visionTraining&&epoch==gate.epoch()&&SystemClock.elapsedRealtime()>=visionTrainingUntil)
    stop("Обучение 60 секунд завершено · признаки сохранены");
  },60_000);
  note="Обучение "+profileLabel()+" · 60 секунд · только наблюдение";update();
 }
 private void trainingBoardFrame(long epoch){
  if(!visionTraining||epoch!=gate.epoch()||focusPaused)return;
  if(SystemClock.elapsedRealtime()>=visionTrainingUntil){stop("Обучение завершено · модель сохранена");return;}
  captureImage(epoch,(image,ticket,ms)->{
   if(!visionTraining||epoch!=gate.epoch())return;
   Rect r=new Rect(boardRoi),excluded=panelBounds();
   long frameAt=lastShotTimestamp;
   visionTrainingFrames++;
   if(selectedProfile==9){
    BubbleVision.Read read=BubbleVision.read(image::getPixel,image.getWidth(),image.getHeight(),
      r.left,r.top,r.right,r.bottom,excluded.left,excluded.top,excluded.right,excluded.bottom,
      trainingPreviousBubble,strictVision,learnedBubbleLauncher);
    if(read.usable()){
     BubbleBoard board=read.board();float fraction=board.launcherX/r.width();
     if(trainingPreviousBubble!=null&&trainingPreviousBubble.sameGeometry(board)){
      if(++trainingBubbleStable>=2&&fraction>=.35f&&fraction<=.65f){
       learnedBubbleLauncher=fraction;
       getSharedPreferences("vision-training",MODE_PRIVATE).edit()
        .putFloat(visionTrainingScope+".launcher",fraction).apply();
      }
     }else trainingBubbleStable=0;
     trainingPreviousBubble=board;
    }else{
     trainingPreviousBubble=null;trainingBubbleStable=0;
     for(int i=0;i<3;i++)observeNovelAppearance(image,r,.42f+i*.08f,.87f,frameAt);
    }
   }else if(gridSelected()){
    GridPuzzleVision.Observation obs=GridPuzzleVision.detect(image::getPixel,r.left,r.top,r.right,r.bottom,
      gridConfig.rows,gridConfig.cols,excluded.left,excluded.top,excluded.right,excluded.bottom,frameAt,
      gridPalette,GridProfileRules.protectSkulls(selectedProfile),selectedProfile==6);
    // A stale palette is an observation failure, not a reason to invent
    // missing cell colours. Independently reconstruct from actual pixels.
    GridPuzzleVision.Observation hypothesis=obs;
    if(!obs.usable()&&gridPalette!=null)
     hypothesis=GridPuzzleVision.detect(image::getPixel,r.left,r.top,r.right,r.bottom,
      gridConfig.rows,gridConfig.cols,excluded.left,excluded.top,excluded.right,excluded.bottom,
      frameAt,null,GridProfileRules.protectSkulls(selectedProfile),selectedProfile==6);
    if(hypothesis.usable()&&trainingPreviousGrid!=null&&trainingPreviousGrid.usable()
      &&hypothesis.signature()==trainingPreviousGrid.signature()
      &&hypothesis.timestampMs>trainingPreviousGrid.timestampMs)trainingStableGrid++;
    else trainingStableGrid=hypothesis.usable()?1:0;
    if(trainingStableGrid==3){
      gridPalette=hypothesis.palette();
      getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit()
        .putString(gridKey()+".palette",gridPalette.encode()).apply();
    }
    trainingPreviousGrid=hypothesis;
    for(int index:obs.unknownIndices()){
     GridPuzzleVision.CellReason reason=obs.reason(index/gridConfig.cols,index%gridConfig.cols);
     if(reason==GridPuzzleVision.CellReason.EXCLUDED_OVERLAY||reason==GridPuzzleVision.CellReason.PROTECTED_SKULL)continue;
     observeNovelAppearance(image,r,(index%gridConfig.cols+.5f)/gridConfig.cols,
       (index/gridConfig.cols+.5f)/gridConfig.rows,frameAt);
    }
   }else{
    try{
     Color2048Reader.read(image::getPixel,image.getWidth(),image.getHeight(),r.left,r.top,r.right,r.bottom);
    }catch(IllegalArgumentException unknown){
     // Repeated unknowns become appearance exemplars, NOT guessed tile values.
     for(int row=0;row<4;row++)for(int col=0;col<4;col++){
      float x=(col+.30f)/4,y=(row+.24f)/4;
      int color=image.getPixel(r.left+Math.round(x*r.width()),r.top+Math.round(y*r.height()));
      int high=Math.max(color>>16&255,Math.max(color>>8&255,color&255));
      int low=Math.min(color>>16&255,Math.min(color>>8&255,color&255));
      if(high-low>40||high<140)observeNovelAppearance(image,r,x,y,frameAt);
     }
    }
   }
   if(visionTrainingFrames%5==0)persistVisionTraining();
   note="Учу распознавание · кадров "+visionTrainingFrames+" · новых форм "+visionMemory.size()
    +" · устойчивых "+visionMemory.stableCount()+" · осталось "
    +Math.max(0,(visionTrainingUntil-SystemClock.elapsedRealtime()+999)/1000)+" с";
   update();
   if(visionTraining&&epoch==gate.epoch())postBoardTask(epoch,captureDelay(),()->trainingBoardFrame(epoch));
  });
 }
 private void removeOverlay(View view){if(view!=null&&wm!=null)CaptureCleanup.run(()->wm.removeViewImmediate(view));}
 private void clearPanel(){View old=panel;panel=null;controls=null;state=null;miniBar=null;miniState=null;collapseButton=null;strictVisionButton=null;layout=null;consentPanelDetached=false;panelRegistered=false;panelCompact=false;manualControls.clear();removeOverlay(old);}
 /** A missing/stale WindowManager attachment never leaves input authority live. */
 private boolean updatePanelLayout(){
  if(panel==null||layout==null||wm==null||consentPanelDetached||destroying)return false;
  try{
   Point size=new Point();wm.getDefaultDisplay().getRealSize(size);
   int width=layout.width>0?layout.width:panel.getWidth(),height=Math.max(dp(48),panel.getHeight());
   layout.x=Math.max(0,Math.min(layout.x,Math.max(0,size.x-width)));
   layout.y=Math.max(0,Math.min(layout.y,Math.max(0,size.y-height-dp(24))));
   // addView registers synchronously, while isAttachedToWindow becomes true at
   // the first traversal. Repeated show/resize before that traversal must update.
   if(panelRegistered)wm.updateViewLayout(panel,layout);else{wm.addView(panel,layout);panelRegistered=true;}
   return true;
  }catch(RuntimeException|OutOfMemoryError error){
   permit.revoke();gate.stop();clearPanel();
   if(!destroying)handler.post(()->stop("Панель недоступна · откройте LocalPilot и нажмите «Показать панель»"));
   return false;
  }
 }
 public void recoverPanel(){stop("Панель восстановлена · выберите окно игры");browserProfileConfirmed=false;confirmedProfileScope="";showPanel();if(layout!=null){layout.x=0;layout.y=dp(48);updatePanelLayout();}update();}
 private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density);}
 private void row(String a,Runnable ar,String b,Runnable br){row(a,ar,b,br,false);}
 private void manualRow(String a,Runnable ar,String b,Runnable br){row(a,ar,b,br,true);}
 private void single(String label,Runnable callback){Button v=new Button(this);v.setText(label);v.setTextSize(12);v.setOnClickListener(x->callback.run());controls.addView(v,new LinearLayout.LayoutParams(-1,dp(40)));}
 private void row(String a,Runnable ar,String b,Runnable br,boolean needsInput){LinearLayout line=new LinearLayout(this);for(int i=0;i<2;i++){Button v=new Button(this);v.setText(i==0?a:b);v.setTextSize(12);Runnable r=i==0?ar:br;v.setOnClickListener(x->r.run());if(needsInput)manualControls.add(v);line.addView(v,new LinearLayout.LayoutParams(0,dp(40),1));}(controls==null?panel:controls).addView(line);}
 public void hidePanel(){try{stop("STOP",false);}finally{clearPanel();}}
 private String captureCounters(){return "Захват: кадры="+captureFrames+" · READ="+captureReads+" · решения="+captureDecisions+" · ввод="+captureSent+" · ACK="+captureCompleted+(playingJumper?" · MediaProjection pacerAccepted="+captureAcceptedFrames+" · skippedFrames="+captureSkippedFrames+" (pacing="+captureSkippedThrottle+", idle="+captureSkippedUnwanted+", clock="+captureSkippedClock+")":" · Accessibility capture (MediaProjection counters N/A)");}
 private void update(){
  boolean inputReady=gate.armed()&&!gate.paused()&&permit.allows(gate.epoch(),SystemClock.elapsedRealtime());for(Button control:manualControls)control.setEnabled(inputReady&&!busy);
  long renderNow=SystemClock.elapsedRealtime();if(playingJumper&&renderNow-lastPanelRender<100)return;lastPanelRender=renderNow;
  if(miniState!=null){
   String miniLabel=playingGrid
     ?(selectedProfile==9?"Шипучка · READ"+captureReads+" · ввод"+captureSent:
       gridConfig.rows+"×"+gridConfig.cols+" · READ"+captureReads+" · ввод"+captureSent)
     :playingJumper?captureStartup.label()+" · READ"+captureReads+" · ввод"+captureSent
     :gate.armed()?"Окно выбрано":"STOP";
   miniState.setText(miniLabel+"\n"+note);
  }
  if(state!=null)state.setText((strictVision?"Строго":"Мягко")+" · "+profileLabel()+" · "+(manualVisualRoi?"область вручную":visualRoi!=null?"боковые поля убраны":"область авто")+"\n"+note+"\n"+(gate.armed()?targetLabel+" · "+(inputReady?"ввод включён":"наблюдение"):"Нажмите Старт или выберите Окно")+(captureSession>0||playingGrid?"\n"+captureCounters():"")+(collecting?"\nСбор примеров включён":""));
 }
 private AccessibilityNodeInfo windowRoot(AccessibilityWindowInfo window){return Build.VERSION.SDK_INT>=33?window.getRoot(0):window.getRoot();}
 private AccessibilityNodeInfo appRoot(){for(AccessibilityWindowInfo w:getWindows())if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION&&w.isFocused()){AccessibilityNodeInfo r=windowRoot(w);if(r!=null){if(r.getWindowId()==w.getId())return r;r.recycle();}}return null;}
 private boolean unlocked(){return ((PowerManager)getSystemService(POWER_SERVICE)).isInteractive()&&!((KeyguardManager)getSystemService(KEYGUARD_SERVICE)).isKeyguardLocked();}
 private void arm(){stop("Привязка");if(busy){note="Дождитесь завершения жеста";update();return;}
  if(org.localpilot.shared.HarnessCoordinator.nes().hasPending()||
     org.localpilot.shared.HarnessCoordinator.nes().actionInFlight()){
   note="STOP: NES-агент занимает ввод; переключение Android запрещено";update();return;
  }
  AccessibilityNodeInfo r=appRoot();try{if(r==null||!unlocked()){note="Нет активного приложения";update();return;}target=String.valueOf(r.getPackageName());targetLabel=applicationLabel(target);targetIsBrowser=browserTarget();armedBounds=windowBounds(r);if(armedBounds.isEmpty()){note="Нет границ окна";update();return;}retainVisualScope(r);gate.arm(target,r.getWindowId(),armedBounds.width(),armedBounds.height());if(automatic())permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());note=automatic()?"Окно выбрано · нажмите Старт":"Только наблюдение";update();}finally{if(r!=null)r.recycle();}}
 private String applicationLabel(String packageName){try{return String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(packageName,0)));}catch(Exception e){return packageName;}}
 private void stop(String reason){stop(reason,true);}
 private void stop(String reason,boolean allowBoundsRebind){
  if(playingGrid&&selectedProfile==9)bubbleSession.stop();
  long stopEpoch=gate.epoch(),stopAt=SystemClock.uptimeMillis();
  boolean stoppedGame=playingJumper||playingGrid||playing2048||playingMini;
  boolean wasArmed=gate.armed();
  Rect priorBounds=new Rect(armedBounds),currentBounds=new Rect();
  AccessibilityNodeInfo stopRoot=null;
  try{stopRoot=appRoot();if(stopRoot!=null)currentBounds=windowBounds(stopRoot);}
  catch(RuntimeException ignored){/* Never block STOP on window metadata. */}
  finally{if(stopRoot!=null)stopRoot.recycle();}
  boolean boundsJustChanged=lastBoundsRejectionEpoch==stopEpoch
    &&lastBoundsRejectionUptimeMs>=0&&stopAt-lastBoundsRejectionUptimeMs>=0
    &&stopAt-lastBoundsRejectionUptimeMs<=750;
  boolean rebindAfterStop=allowBoundsRebind&&wasArmed&&"ru.beru.android".equals(target)
    &&manualVisualRoi&&visualRoi!=null
    &&(reason.contains("TARGET_BOUNDS_CHANGED")||boundsJustChanged);
  Rect rebindRoi=visualRoi==null?null:new Rect(visualRoi);
  if(!reason.startsWith("Экспорт")){lastStopReason=reason;lastStopSessionId=stopEpoch;lastStopUptimeMs=stopAt;}
  if(playingJumper||playingGrid||playing2048||playingMini||wasArmed||autoLeft>0)try{
   lastActiveSessionId=stopEpoch;
   lastSessionReport=diagnosticState()
     +"\nSTOP_SNAPSHOT wasBound="+wasArmed+" reason="+reason+" session_epoch="+stopEpoch
     +" uptime_ms="+stopAt+" armedBounds="+priorBounds.toShortString()
     +" currentBounds="+currentBounds.toShortString();
  }catch(RuntimeException|OutOfMemoryError ignored){lastSessionReport="Сеанс остановлен; метаданные недоступны";}
  if(playingGrid&&selectedProfile==9)
   lastBubbleSessionReport=bubbleSession.report()+"\n"+bubbleSession.rewardReport()+" decision="+bubbleDecisionReason;
  // Stable, non-identifying event for script-driven Termux/Windows diagnosis.
  // Never log game package, raw user message, screenshot or ROI coordinates.
  android.util.Log.i("LocalPilotStop","STOP code="+AuditStopCode.from(reason)
    +" epoch="+stopEpoch+" profile="+selectedProfile+" sent="+captureSent
    +" ack="+captureCompleted+" grid_verified="+gridVerified);
  board2048Stalls.reset();
  permit.revoke();gate.stop();browserSceneGate.reset();visionV2.reset();visionV2Snapshot=null;
  rebindGeneration++;rebindStability.reset();
  if(playingJumper)CrashDiagnostics.captureStopped();
  // Save measured physics before reset, including measurements made while no
  // gesture was needed. Stopping a session is not a new round loss.
  if(playingJumper&&jumperCaptureReady)CaptureCleanup.run(()->persistArcadeModel(false));
  if(visionTraining)persistVisionTraining();
  visionTraining=false;visionTrainingUntil=0;trainingPreviousGrid=gridAdaptiveCandidate=null;trainingStableGrid=gridAdaptiveFrames=gridUnknownStreak=0;trainingPreviousBubble=null;trainingBubbleStable=0;
  captureStartup.stop(SystemClock.elapsedRealtime());clearDiagnosticFrame();arcadeSceneGeneration++;
  playingGrid=false;gridSession.reset();gridPalette=null;gridPendingDecision=null;gridUnknownReasons="none";bubbleSession.reset();bubbleGeometry=null;
  arcadeLastUsable=null;arcadeController.reset();arcadeFeedback.reset();jumperFeedback.reset();jumperProgressGuard.reset();arcadeState=null;arcadeBefore=null;arcadePending=null;arcadeAck=false;
  boolean stopJumper=playingJumper||jumperCaptureReady||jumperConsentPending;
  playingJumper=false;jumperCaptureReady=false;jumperConsentPending=false;jumperVisionPending=false;jumperAwaitingVerification=false;jumperCalibrationPending=false;jumperState=null;jumperTracking.reset();
  if(stoppedGame)browserProfileConfirmed=false;
  customCalibrationPending=false;View custom=customCalibrationOverlay;customCalibrationOverlay=null;removeOverlay(custom);
  synchronized(jumperFrameLock){Bitmap queued;while((queued=jumperQueuedFrames.poll())!=null)if(!queued.isRecycled())queued.recycle();}
  View calibration=jumperCalibrationOverlay;jumperCalibrationOverlay=null;removeOverlay(calibration);
  if(stopJumper)CaptureCleanup.run(()->stopService(new Intent(this,JumperCaptureService.class)));
  // The stop belongs to the epoch being disarmed, not the new epoch.
  panelCoverRecoveryAttempts=0;
  auditAt(SafeJournal.Event.STOP,0,AuditStopCode.from(reason),stopEpoch);boardSearch.reset();boardReadMisses=0;boardReadGeneration++;windowFocus.reset();focusPaused=false;focusWatch=false;focusWatchId++;autoLeft=0;playing2048=false;colored2048=false;colorSession.reset();playingMini=false;discoveringBoard=false;boardRoi=null;
  if(visionPending){visionPending=false;visionRequest++;if(visionTask!=null)visionTask.cancel(true);visionTask=null;metrics.cancelled(StageMetrics.Stage.READ);}
  if(captureBusy){metrics.cancelled(StageMetrics.Stage.CAPTURE);captureBusy=false;pendingCapture=++captureCounter;}
  if(overlayDialog!=null){AlertDialog old=overlayDialog;overlayDialog=null;CaptureCleanup.run(old::dismiss);}
  if(preview!=null){AlertDialog old=preview;preview=null;CaptureCleanup.run(old::dismiss);}View oldPicker=picker;picker=null;removeOverlay(oldPicker);
  handler.removeCallbacksAndMessages(null);note=reason;restoreConsentPanel();update();
  if(rebindAfterStop&&rebindRoi!=null)beginBoundsRebind(stopEpoch,rebindRoi);
 }
 private void failStage(StageMetrics.Stage stage,String code,String message){metrics.failure(stage,code);stop(stage+" / "+code+": "+message);compact(false);}
 private String invalidReason(ActionGate.Ticket t){return invalidReason(t,false);}
 private String invalidReason(ActionGate.Ticket t,boolean completion){return windowRejection(t,completion,false);}
 /** Read-only notifications observe identity; real inputs always validate their original ticket. */
 private String windowRejection(ActionGate.Ticket ticket,boolean completion,boolean observationOnly){
  AccessibilityNodeInfo root=null;
  try{
   if(!gate.armed())return "NOT_BOUND";if(!unlocked())return "DEVICE_LOCKED";
   root=appRoot();if(root==null)return "TARGET_WINDOW_UNAVAILABLE";
   Rect bounds=windowBounds(root);String pkg=String.valueOf(root.getPackageName());int id=root.getWindowId();
   if(!unlocked())return "DEVICE_LOCKED";if(!target.equals(pkg))return "TARGET_APP_CHANGED";if(bounds.isEmpty())return gate.identityRejection(pkg,id,0,0);if(!bounds.equals(armedBounds)){
    DisplayGeometry geometry=readDisplayGeometry();
    lastBoundsRejectionEpoch=gate.epoch();
    lastBoundsRejectionUptimeMs=SystemClock.uptimeMillis();
    lastBoundsRejection="armedBounds="+armedBounds.toShortString()
      +" currentBounds="+bounds.toShortString()
      +" displayGeometry="+(geometry==null?"unavailable":geometry.width()+"x"+geometry.height()+"/rotation="+geometry.rotation())
      +" timestamp_ms="+System.currentTimeMillis()+" uptimeMillis="+lastBoundsRejectionUptimeMs
      +" session_epoch="+lastBoundsRejectionEpoch;
    // Android 16/MIUI sometimes reports [0,H][W,2H] for the SAME
    // accessibility window on a W×H display. Do not normalize or act on
    // this rectangle. Use the existing bounded read-only focus watcher;
    // any in-flight unverified action still hard-stops in deferFocus().
    if(geometry!=null&&gate.matches(pkg,id,bounds.width(),bounds.height())
      &&WindowFocus.impossibleScreenOffset(bounds.left,bounds.top,bounds.right,bounds.bottom,
        geometry.width(),geometry.height()))
     return "WINDOW_STATE_UNAVAILABLE";
    return "TARGET_BOUNDS_CHANGED";
   }
   long now=SystemClock.elapsedRealtime();
   // A slow Binder query is not an expired action in this read-only path.
   if(observationOnly)return gate.identityRejection(pkg,id,bounds.width(),bounds.height());
   return completion?gate.completionRejection(ticket,now,pkg,id,bounds.width(),bounds.height()):gate.rejection(ticket,now,pkg,id,bounds.width(),bounds.height());
  }catch(RuntimeException error){return "WINDOW_STATE_UNAVAILABLE";}
  finally{if(root!=null)root.recycle();}
 }
 /** A non-focused target is visible only if its own application window still
  * exposes the original bounds. This is observation evidence, not input authority.
  * Foreign full-screen applications revoke the extended grace immediately. */
 private boolean unchangedTargetVisible(){
  if(target.isEmpty()||armedBounds.isEmpty()||!unlocked())return false;
  try{
   java.util.List<AccessibilityWindowInfo> windows=getWindows();
   if(windows==null)return false;
   boolean targetSeen=false;
   for(AccessibilityWindowInfo window:windows){
    if(window==null||window.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION)continue;
    Rect found=new Rect();window.getBoundsInScreen(found);
    AccessibilityNodeInfo node=window.getRoot();
    if(node==null)continue;
    String pkg;
    try{pkg=String.valueOf(node.getPackageName());}finally{node.recycle();}
    if(target.equals(pkg)&&found.equals(armedBounds))targetSeen=true;
    else if(!target.equals(pkg)&&found.width()>=armedBounds.width()*.95f
       &&found.height()>=armedBounds.height()*.95f&&Rect.intersects(found,armedBounds))
       return false;
   }
   return targetSeen;
  }catch(RuntimeException unavailable){return false;}
 }
 /** Pause retains capture/calibration, but invalidates every pre-pause action ticket. */
 private boolean deferFocus(String reason){
  if("FOCUS_CHANGED".equals(reason))return true; // stale callback/plan, never retry its action
  if(!(playingJumper||playing2048||playingGrid||discoveringBoard)||!WindowFocus.transientLoss(reason))return false;
  if(windowFocus.observe(gate.epoch(),reason,SystemClock.elapsedRealtime(),unchangedTargetVisible())!=WindowFocus.State.WAITING)return false;
  if(WindowFocus.interruptedArcade(playingJumper,arcadePending!=null,jumperAwaitingVerification)||WindowFocus.interrupted2048(playing2048,before2048!=null)){stop("Фокус потерян во время непроверенного жеста · STOP");return true;}
  if(!focusPaused){
   focusPaused=true;gate.pause();boardReadGeneration++;arcadeSceneGeneration++;visionV2.reset();visionV2Snapshot=null;
   arcadeFeedback.reset();jumperFeedback.reset();jumperProgressGuard.reset();arcadeController.nextRound();
   jumperAwaitingVerification=false;jumperResponsePaused=false;jumperResponseFailures=0;
   arcadePending=null;arcadeBefore=null;arcadeLastUsable=null;arcadeState=null;jumperState=null;jumperTracking.reset();
   captureBusy=false;pendingCapture=++captureCounter;
   if(visionPending&&visionTask!=null){visionTask.cancel(true);visionTask=null;}visionPending=false;visionRequest++;
   gridSession.invalidateCandidate();bubbleSession.invalidateCandidate();
   android.util.Log.i("LocalPilotStop","PAUSE code="+reason+" epoch="+gate.epoch()+" input=disabled");
   note="Фокус временно потерян · ввод приостановлен, захват сохранён";update();
  }
  if(!focusWatch){focusWatch=true;long epoch=gate.epoch(),watch=++focusWatchId;handler.postDelayed(()->watchFocus(epoch,watch),75);}
  return true;
 }
 private void watchFocus(long epoch,long watch){
  if(epoch!=gate.epoch()||!focusPaused||watch!=focusWatchId)return;
  String reason=windowRejection(null,false,true);
  boolean targetVisible=unchangedTargetVisible();
  WindowFocus.State state=windowFocus.observe(epoch,reason,SystemClock.elapsedRealtime(),targetVisible);
  if(state==WindowFocus.State.STOP){focusWatch=false;stop("Фокус не восстановлен за ограниченное окно ожидания — STOP ["+reason+"] visible="+targetVisible);return;}
  if(state==WindowFocus.State.WAITING){
   note="WAIT_WINDOW_FOCUS: ввод запрещён, цель "+(targetVisible?"видна":"временно недоступна");update();
   handler.postDelayed(()->watchFocus(epoch,watch),75);return;
  }
  gate.resume();focusPaused=false;focusWatch=false;focusWatchId++;focusRecoveredAt=SystemClock.elapsedRealtime();
  android.util.Log.i("LocalPilotStop","RECOVER focus=verified epoch="+epoch+" old_tickets=invalid");
  note="Прежнее окно восстановлено · ожидаю свежий кадр";update();
  if(playingGrid)scheduleGrid(epoch);
  else if(playing2048)postBoardTask(epoch,captureDelay(),()->round2048(epoch));
  else if(discoveringBoard)postBoardTask(epoch,captureDelay(),()->findAutomaticBoard(epoch,SystemClock.elapsedRealtime()));
 }
 /** Re-arm only after 600 ms of stable focused Market geometry, valid manual ROI,
  * and measured STOP-panel separation. Never resume the old game loop or permit. */
 private void beginBoundsRebind(long oldEpoch,Rect roi){
  long stoppedEpoch=gate.epoch(),generation=rebindGeneration;
  rebindStability.reset();
  attemptBoundsRebind(oldEpoch,stoppedEpoch,generation,new Rect(roi),SystemClock.uptimeMillis()+6000);
 }
 private void attemptBoundsRebind(long oldEpoch,long stoppedEpoch,long generation,Rect roi,long until){
  if(destroying||generation!=rebindGeneration||gate.epoch()!=stoppedEpoch||gate.armed())return;
  long now=SystemClock.uptimeMillis();
  if(now>until){note="REBOUND_TIMEOUT: выберите Окно заново";update();return;}
  AccessibilityNodeInfo root=null;Rect current=new Rect();int id=-1;DisplayGeometry geometry=null;
  try{
   root=appRoot();
   if(root!=null&&unlocked()&&"ru.beru.android".equals(String.valueOf(root.getPackageName()))){
    id=root.getWindowId();current=windowBounds(root);geometry=readDisplayGeometry();
   }
  }catch(RuntimeException ignored){/* Metadata loss never authorizes input. */}
  finally{if(root!=null)root.recycle();}
  if(geometry==null||current.isEmpty()||!current.contains(roi)){
   if(!current.isEmpty()&&!current.contains(roi)){
    note="REBOUND_ROI_OUTSIDE_WINDOW: выделите область заново";update();return;
   }
   rebindStability.reset();handler.postDelayed(()->attemptBoundsRebind(oldEpoch,stoppedEpoch,generation,roi,until),120);return;
  }
  final Rect verifiedBounds=new Rect(current);final int windowId=id;final DisplayGeometry verifiedDisplay=geometry;
  boolean stable=rebindStability.observe(oldEpoch,"ru.beru.android",id,
     current.left,current.top,current.right,current.bottom,
     geometry.width(),geometry.height(),geometry.rotation(),now);
  if(!stable){
   handler.postDelayed(()->attemptBoundsRebind(oldEpoch,stoppedEpoch,generation,roi,until),120);return;
  }
  compact(true);
  afterPanelLayout(()->{
   if(generation!=rebindGeneration||gate.epoch()!=stoppedEpoch||gate.armed())return;
   // Bubble uses active-object geometry; other profiles retain full-ROI separation.
   final boolean bubbleRebind=selectedProfile==9;
   if(!(bubbleRebind?moveBubblePanelAway(roi,verifiedBounds):movePanelAway(roi,verifiedBounds))){
    note="REBOUND_PANEL_UNSAFE: STOP не помещается";update();return;
   }
   afterPanelLayout(()->{
    if(generation!=rebindGeneration||gate.epoch()!=stoppedEpoch||gate.armed())return;
    AccessibilityNodeInfo check=null;
    try{
     check=appRoot();DisplayGeometry latest=readDisplayGeometry();
     if(check==null||!unlocked()
       ||!"ru.beru.android".equals(String.valueOf(check.getPackageName()))
       ||check.getWindowId()!=windowId||!verifiedBounds.equals(windowBounds(check))
       ||latest==null||latest.requiresRebind(verifiedDisplay)
       ||!verifiedBounds.contains(roi)||!rebindPanelClear(roi,bubbleRebind)){
      note="REBOUND_VERIFY_FAILED: проверьте Окно/Область";update();return;
     }
     armedBounds=new Rect(verifiedBounds);visualRoi=new Rect(roi);manualVisualRoi=true;
     visualOwner="ru.beru.android";visualWindow=windowId;visualWindowBounds.set(verifiedBounds);
     target="ru.beru.android";targetLabel=applicationLabel(target);explicitWindow=true;boardRoi=null;
     clearDiagnosticFrame();gate.arm(target,windowId,verifiedBounds.width(),verifiedBounds.height());
     permit.revoke();note="Окно ru.beru.android перепривязано · нажмите Старт";update();
    }finally{if(check!=null)check.recycle();}
   });
  });
 }
 private boolean valid(ActionGate.Ticket t){return invalidReason(t)==null;}
 private void manual(int dx,int dy){if(autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){stop("Авторежим остановлен; нажмите ещё раз");return;}if(!gate.armed()){note="Сначала нажмите «Привязать»";update();return;}if(!permit.allows(gate.epoch(),SystemClock.elapsedRealtime())){note="Нажмите «Разрешить ввод» для запуска";update();return;}float x=armedBounds.left+Math.min(.99f,nx/100f)*armedBounds.width(),y=armedBounds.top+Math.min(.99f,ny/100f)*armedBounds.height();send(x,y,x+dx*armedBounds.width()*.18f,y+dy*armedBounds.height()*.18f,gate.offer(SystemClock.elapsedRealtime()),null);}
 private boolean audit(SafeJournal.Event event,long request,long metric){return auditAt(event,request,metric,gate.epoch());}
 private boolean auditAt(SafeJournal.Event event,long request,long metric,long scope){try{if(journal==null)return false;journal.append(event,scope,request,SystemClock.elapsedRealtime(),metric);return true;}catch(java.io.IOException|RuntimeException e){journal=null;permit.revoke();note="Журнал недоступен: ввод заблокирован";return false;}}
 public byte[] exportAudit()throws java.io.IOException{stop("Экспорт: ввод остановлен");if(journal!=null)return journal.snapshot();throw new java.io.IOException("Журнал недоступен; исходник audit-v1.log сохранён");}
 private boolean automatic(){return getSharedPreferences(MainActivity.PREF,MODE_PRIVATE).getBoolean("auto_control",true);}
 public void setAutomatic(boolean enabled){getSharedPreferences(MainActivity.PREF,MODE_PRIVATE).edit().putBoolean("auto_control",enabled).apply();stop(enabled?"Автоуправление включено; выберите игру":"Только наблюдение");}
 private void allowManual(){if(busy||discoveringBoard||playingJumper)return;getSharedPreferences(MainActivity.PREF,MODE_PRIVATE).edit().putBoolean("auto_control",true).apply();if(!gate.armed())arm();if(gate.armed()){permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());note="Ввод включён до STOP";update();}}

 private void startJumper(){startVisualArcade(ArcadeProfile.ARI);}
 private void startVisualArcade(ArcadeProfile profile){
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){note="Сначала остановите другой режим";update();return;}
  if(profile==null||!requireScriptController(GameScriptCatalog.Controller.valueOf(profile.name())))return;
  if(explicitWindow&&(!gate.armed()||!valid(gate.offer(SystemClock.elapsedRealtime())))){note="Выбранное окно недоступно · выберите Окно снова";update();return;}
  if(!gate.armed()||!valid(gate.offer(SystemClock.elapsedRealtime())))arm();
  if(!gate.armed()||!unlocked()){note="Откройте игру, выберите её окно и подходящий профиль на панели";update();return;}
  if(!VisualGameTarget.allowed(target,getPackageName())){note="Выберите приложение с игрой вместо системного окна";update();return;}
  if(!visionTraining&&!automatic()&&!permit.allows(gate.epoch(),SystemClock.elapsedRealtime())){note="Сначала разрешите ввод для этой сессии";update();return;}
  if(automatic()&&!visionTraining)permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());
  learningSlot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+target,"default");JumperPolicy.reset();
  String scope=VisualGameTarget.key(target,learningSlot,profile);
  controlMode=Math.max(0,Math.min(2,getSharedPreferences("controls",MODE_PRIVATE).getInt(scope,0)));
  customVision=null;customVisionRoiScope=null;String savedVision=getSharedPreferences("custom-vision",MODE_PRIVATE).getString(scope,null);
  if(savedVision!=null)try{
   customVision=CustomVisionConfig.decode(savedVision);
   customVisionRoiScope=getSharedPreferences("custom-vision",MODE_PRIVATE).getString(scope+".roi-v1",null);
  }catch(IllegalArgumentException ignored){note="Калибровка повреждена · восстановите стандартное распознавание через Ещё";update();return;}
  modelSlot=VisualGameTarget.modelSlot(learningSlot,controlMode,customVision==null?null:customVision.encode());
  captureProfile=profile;visionV2.reset();visionV2Snapshot=null;jumperResponseFailures=0;jumperResponsePaused=false;arcadeLastUsable=null;arcadeController.reset();if(arcadeLearning!=null){arcadeController.restore(arcadeLearning.get(target,modelSlot,profile));JumperPolicy.restore(arcadeLearning.get(target,modelSlot,ArcadeProfile.ARI));if(profile==ArcadeProfile.PADDLE)arcadeController.installPaddleTransfer(arcadeLearning.paddleTransfer(target,modelSlot));}installRealGameNeural(profile);arcadeFeedback.reset();clearDiagnosticFrame();sceneRecovery.reset();arcadeRoundSeen=false;arcadeState=null;arcadeBefore=null;arcadePending=null;arcadeAck=false;
  jumperFeedback.reset();jumperProgressGuard.reset();
  arcadeVerified=0;arcadeLastAction=0;
  roundOutcome.reset();
  jumperColorProfile=profile==ArcadeProfile.ARI?loadJumperColors(target):null;
  playingJumper=true;jumperConsentPending=true;jumperCaptureReady=false;
  jumperState=null;jumperTracking.reset();jumperAwaitingVerification=false;jumperLastActionMs=0;compact(true);positionJumperStopPanel();
  CrashDiagnostics.phase("CAPTURE_CONSENT");
  captureFrames=captureReads=captureDecisions=captureSent=captureCompleted=0;
  captureAcceptedFrames=captureSkippedFrames=captureSkippedThrottle=captureSkippedUnwanted=captureSkippedClock=0;
  captureSession=captureStartup.begin(SystemClock.elapsedRealtime());
  watchCaptureStartup(captureSession);
  note="1/5 · Подтвердите захват всего экрана Android";update();
  // Android/OEM consent buttons may reject touches while another window overlays them.
  // Remove our window completely until the system consent Activity has closed.
  detachPanelForConsent();
  if(!captureSessionActive(captureSession))return;
  try{startActivity(new Intent(this,JumperCaptureConsentActivity.class).putExtra(JumperCaptureService.EXTRA_SESSION,captureSession).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK));}
  catch(RuntimeException error){stop("Не удалось открыть разрешение захвата экрана");}
 }

 private void detachPanelForConsent(){if(panel!=null&&!consentPanelDetached){View old=panel;consentPanelDetached=true;if(CaptureCleanup.run(()->wm.removeViewImmediate(old)))panelRegistered=false;else{clearPanel();stop("Не удалось убрать панель перед разрешением захвата");}}}
 private void restoreConsentPanel(){if(panel!=null&&consentPanelDetached&&!destroying){consentPanelDetached=false;updatePanelLayout();update();}}
 public void captureConsentUiClosed(long id){if(id==captureSession)restoreConsentPanel();}
 /** Only an explicit transfer from native training can change the next
  * real PADDLE policy. No live gesture/permit may survive this operation. */
 public String installPaddleTransfer(PaddleTransfer.Candidate candidate){
  if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())
   return "Перенос модели: требуется основной поток";
  if(candidate==null||!candidate.eligible()||arcadeLearning==null)
   return "Перенос модели: проверка обучения не пройдена";
  if(gate.armed()||busy||playingJumper||playingGrid||playing2048||playingMini||visionTraining)
   return "Сначала нажмите STOP и остановите реальную игру";
  if(selectedProfile!=1||captureProfile!=ArcadeProfile.PADDLE
    ||target==null||!VisualGameTarget.allowed(target,getPackageName())
    ||modelSlot==null||modelSlot.isEmpty())
   return "Сначала выберите и остановите настоящий профиль Карканоид";
  try{
   arcadeLearning.savePaddleTransfer(target,modelSlot,PaddleTransfer.encode(candidate));
   learningStatus="Кандидат из учебной физики сохранён для "+target+" / "+modelSlot;
   return "Перенесено в игровую модель Карканоида. Запустите игру заново; жесты проверяются по кадрам.";
  }catch(java.io.IOException|IllegalArgumentException error){
   return "Перенос не удался: "+error.getClass().getSimpleName();
  }
 }
 private void installRealGameNeural(ArcadeProfile profile){
  if(arcadeLearning==null||profile==ArcadeProfile.ARI)return;
  String saved=arcadeLearning.realGameNeural(target,modelSlot,profile);
  try{
   arcadeController.installRealGameNeural(saved==null
      ?new RealGameNeuralCritic(profile)
      :RealGameNeuralCritic.decode(saved,profile));
  }catch(IllegalArgumentException invalid){
   arcadeController.installRealGameNeural(null);
   learningStatus="Нейросеть не загружена: несовместимый checkpoint. Резервная политика сохранена.";
  }
 }
 private void persistNeuralModel(){
  if(arcadeLearning==null||captureProfile==ArcadeProfile.ARI)return;
  String packed=arcadeController.neuralCheckpoint();
  if(packed==null)return;
  try{arcadeLearning.saveRealGameNeural(target,modelSlot,captureProfile,packed);}
  catch(java.io.IOException failure){
   learningStatus="Не удалось сохранить веса нейросети: "+failure.getClass().getSimpleName();
  }
 }
 private void persistArcadeModel(boolean result){
  if(arcadeLearning==null){learningStatus="Хранилище обучения недоступно";return;}
  String model=captureProfile==ArcadeProfile.ARI?JumperPolicy.model():arcadeController.model();
  try{if(result)arcadeLearning.recordResult(target,modelSlot,captureProfile,model);else arcadeLearning.save(target,modelSlot,captureProfile,model);learningStatus=result?"Проигрыш записан один раз, измеренная физика сохранена":"Модель сохранена";}
  catch(java.io.IOException error){learningStatus="Ошибка сохранения: "+error.getClass().getSimpleName();}
 }

 /** Only the consent handoff may refresh the window ID; the bound app and bounds must match. */
 private boolean waitForCaptureTarget(long now){
  if(!jumperConsentPending||!unlocked())return false;
  AccessibilityNodeInfo root=appRoot();
  try{
   if(root!=null){
    String packageName=String.valueOf(root.getPackageName());
    if(target.equals(packageName)){
     Rect bounds=windowBounds(root);
     if(!bounds.equals(armedBounds))return false;
     boolean allowed=automatic()||permit.allows(gate.epoch(),now);
     gate.arm(target,root.getWindowId(),bounds.width(),bounds.height());
     visualOwner=target;visualWindow=root.getWindowId();visualWindowBounds.set(bounds);
     if(allowed)permit.grantSession(gate.epoch(),now);
     watchArcadeCapture(gate.epoch());
     note="Окно игры восстановлено · проверяю свежий кадр";update();return true;
    }
    if(!getPackageName().equals(packageName)&&!packageName.equals("com.android.systemui")
      &&!packageName.equals("com.android.permissioncontroller")&&!packageName.equals("com.google.android.permissioncontroller"))return false;
   }
   if(now-arcadeCaptureReadyAt<10000){note="Захват включён · ожидаю возврата в "+captureProfile.label;update();return true;}
   return false;
  }finally{if(root!=null)root.recycle();}
 }

 private void positionJumperStopPanel(){
  if(panel==null||layout==null)return;Point size=new Point();wm.getDefaultDisplay().getRealSize(size);
  layout.x=Math.max(0,(size.x-dp(160))/2);
  layout.y=captureProfile==ArcadeProfile.FLAPPY?armedBounds.top+(int)(armedBounds.height()*.73f):Math.max(0,armedBounds.top+dp(4));
  if(!updatePanelLayout())stop("Не удалось разместить панель STOP");
 }

 private void showJumperDiagnostics(){
  if(captureProfile!=ArcadeProfile.ARI){showArcadeDiagnostics();return;}
  if(jumperState==null||jumperState.player==null){showServiceDialog(new AlertDialog.Builder(this).setTitle("Прыгун Ари · диагностика")
    .setMessage("Распознавание запускается после выбора игрового окна и разрешения захвата экрана. Графика игры должна соответствовать профилю.\n"+captureStartup.report())
    .setPositiveButton("Понятно",null).create());return;}
  JumperState s=jumperState;
  String message="Игровое поле: "+s.frameWidth+"×"+s.frameHeight
    +"\nУверенность: "+String.format(java.util.Locale.ROOT,"%.2f",s.confidence)
    +"\nАри: "+Math.round(s.player.centerX())+", "+Math.round(s.player.centerY())
    +" · vx="+Math.round(s.playerVx)+" px/s"
    +"\nПлатформы: "+s.platforms.size()+" · шипы: "+s.hazards.size()
    +"\nКадр: "+s.timestampMs+" мс"
    +"\nКасание подтверждено: "+(jumperAwaitingVerification?"ожидание движения":"да/ещё не выполнялось");
  showServiceDialog(new AlertDialog.Builder(this).setTitle("Прыгун Ари · диагностика").setMessage(message)
    .setPositiveButton("Понятно",null).create());
 }

 private void chooseControlMode(){
  if(selectedProfile==9){note="Шипучка: удержать шар в пушке, навести и отпустить";update();return;}
  if(gridSelected()){note=selectedProfile==11?"Нащупай ход: обмен соседей · черепа не трогаю":selectedProfile==6?"Мэтч Ворлд: обмен соседей · особые клетки пропускаю":selectedProfile==10?"Фишки: прямая цепочка · особые клетки пропускаю":"Фишки: связанная группа · особые клетки пропускаю";update();return;}
  if(selectedProfile>=4){note="Управление 2048: свайпы по выбранному полю";update();return;}
  if(!bindSelectedWindow())return;
  String slot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+target,"default");
  String key=VisualGameTarget.key(target,slot,ArcadeProfile.values()[selectedProfile]);
  overlayMenu("Способ управления",new String[]{"Касания слева / справа; платформа — перетаскивание","Свайпы влево / вправо","Платформа следует за касанием"},i->{getSharedPreferences("controls",MODE_PRIVATE).edit().putInt(key,i).apply();controlMode=i;note="Управление сохранено для этой игры · нажмите Старт";update();});
 }
 private void resetCustomVision(){
  if(selectedProfile==9){stop("Геометрия Шипучки сброшена · нажмите Старт");return;}
  if(gridSelected()){if(!bindSelectedWindow())return;getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit().remove(gridKey()+".palette").apply();gridPalette=null;note="Типы фишек сброшены · нажмите Старт для нового распознавания";update();return;}
  if(selectedProfile==5){if(!bindSelectedWindow())return;getSharedPreferences("color-2048",MODE_PRIVATE).edit().remove(color2048PaletteKey()).apply();colorSession.reset();note="Выученные цвета этой игры сброшены · начинаю с базовых плиток 2, 4, 8, 16";update();return;}
  if(selectedProfile>=4){note="Для 2048 настройте область поля";update();return;}
  if(!bindSelectedWindow())return;
  String slot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+target,"default"),key=VisualGameTarget.key(target,slot,ArcadeProfile.values()[selectedProfile]);
  getSharedPreferences("custom-vision",MODE_PRIVATE).edit().remove(key).remove(key+".roi-v1").apply();customVision=null;customVisionRoiScope=null;
  if(selectedProfile==0){android.content.SharedPreferences.Editor prefs=getSharedPreferences("jumper-vision",MODE_PRIVATE).edit();for(String role:new String[]{"player","platform","hazard"}){prefs.remove(key+"."+role);if(VisualGameTarget.legacyMarket(target)&&slot.equals("default"))prefs.remove(target+"."+role);}prefs.apply();jumperColorProfile=null;}
  note="Стандартное распознавание восстановлено · нажмите Старт";update();
 }
 private void startCustomCalibration(){
  if(selectedProfile==9){note="Шипучка: выделите обычные шары и пушку через Область. Бонусы не распознаются";update();return;}
  if(gridSelected()){configureGrid();return;}
  if(selectedProfile>=4){note="Для 2048 используйте Область и выберите сетку 4×4";update();return;}
  if(selectedProfile==0){startVisualArcade(ArcadeProfile.ARI);if(playingJumper)jumperCalibrationPending=true;return;}
  if(!bindSelectedWindow())return;
  if(!manualVisualRoi){note="Сначала Область → Выделить прямоугольник: только активное игровое поле";update();return;}
  startVisualArcade(ArcadeProfile.values()[selectedProfile]);if(playingJumper)customCalibrationPending=true;
 }

 private boolean gridSelected(){return selectedProfile==6||selectedProfile==7||selectedProfile==10||selectedProfile==11;}
 private GridPuzzlePolicy.Mode gridMode(){return GridProfileRules.mode(selectedProfile);}
 private String gridKey(){String slot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+target,"default");return GridPuzzleConfig.key(target,slot,gridMode())+(selectedProfile==11?".protected-skull-swap-v2":"");}
 private void loadGridConfig(){
  String value=getSharedPreferences("grid-puzzle",MODE_PRIVATE).getString(gridKey()+".config",null);
  try{gridConfig=value==null?new GridPuzzleConfig(selectedProfile==6?8:6,selectedProfile==6?7:6,GridProfileRules.minimum(selectedProfile)):GridPuzzleConfig.decode(value);}
  catch(IllegalArgumentException error){gridConfig=new GridPuzzleConfig(selectedProfile==6?8:6,selectedProfile==6?7:6,GridProfileRules.minimum(selectedProfile));visualRoi=null;manualVisualRoi=false;}
  if(!manualVisualRoi&&gridConfig.fits(armedBounds.width(),armedBounds.height())){
   visualRoi=new Rect(armedBounds.left+Math.round(gridConfig.left*armedBounds.width()),armedBounds.top+Math.round(gridConfig.top*armedBounds.height()),armedBounds.left+Math.round(gridConfig.right*armedBounds.width()),armedBounds.top+Math.round(gridConfig.bottom*armedBounds.height()));manualVisualRoi=true;
  }
 }
 private void saveGridRegion(Rect region){
  gridConfig=gridConfig.region(region.left-armedBounds.left,region.top-armedBounds.top,region.width(),region.height(),armedBounds.width(),armedBounds.height());
  getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit().putString(gridKey()+".config",gridConfig.encode()).apply();
 }
 private void configureGrid(){
  if(!gridSelected()){note="Сначала Игра → Фишки: обмен или группы";update();return;}
  if(!bindSelectedWindow())return;loadGridConfig();
  overlayMenu("Сетка фишек · "+gridConfig.rows+"×"+gridConfig.cols,new String[]{"8×7 (Мэтч Ворлд на снимке)","7×7","6×6","Другие строки и столбцы (3–10)"},i->{if(i<3){int rows=i==0?8:i==1?7:6,cols=i==0?7:rows;setGridSize(rows,cols,GridProfileRules.minimum(selectedProfile));selectVisualRegion();}else showGridSizeForm();});
 }
 private void chooseGridGoal(){
  if(!gridSelected()){note="Сначала Игра → Фишки: обмен или группы";update();return;}if(!bindSelectedWindow())return;
  overlayMenu("Приоритет при выборе хода",new String[]{"Любые фишки","Красные","Жёлтые","Зелёные","Синие","Фиолетовые","Оранжевые"},i->{gridGoal=GridPuzzleGoal.Color.values()[i];getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit().putString(gridKey()+".goal",gridGoal.name()).apply();note="Приоритет сохранён · нажмите Старт. При смене цели выберите цвет заново";update();});
 }
 private void showGridSizeForm(){
  LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(16),0,dp(16),0);
  EditText[] fields=new EditText[3];String[] labels={"Строки (3–10)","Столбцы (3–10)","Минимум фишек в группе (2–10)"};int[] values={gridConfig.rows,gridConfig.cols,gridConfig.minGroup};
  for(int i=0;i<3;i++){TextView label=new TextView(this);label.setText(labels[i]);box.addView(label);fields[i]=new EditText(this);fields[i].setSingleLine(true);fields[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER);fields[i].setText(String.valueOf(values[i]));box.addView(fields[i]);}
  AlertDialog d=new AlertDialog.Builder(this).setTitle("Размер поля").setView(box).setMessage("Ровная прямоугольная сетка. Минимум фишек применяется к удалению групп и прямым цепочкам.")
   .setNegativeButton("Отмена",null).setPositiveButton("Выделить поле",(dialog,which)->{try{setGridSize(Integer.parseInt(fields[0].getText().toString()),Integer.parseInt(fields[1].getText().toString()),Integer.parseInt(fields[2].getText().toString()));selectVisualRegion();}catch(IllegalArgumentException error){note="Строки/столбцы: 3–10; минимум группы: 2–10";update();}}).create();
  overlayDialog=d;d.setOnDismissListener(dialog->{if(overlayDialog==d)overlayDialog=null;});d.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);d.show();
 }
 private void setGridSize(int rows,int cols,int minimum){
  gridConfig=new GridPuzzleConfig(rows,cols,minimum);gridPalette=null;visualRoi=null;manualVisualRoi=false;boardRoi=null;clearDiagnosticFrame();
  getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit().putString(gridKey()+".config",gridConfig.encode()).remove(gridKey()+".palette").apply();
 }
 private String bubbleKey(){return profileChoiceKey(target)+".area";}
 private void saveBubbleRegion(Rect area){
  if(area==null||!armedBounds.contains(area))throw new IllegalArgumentException("bubble area");
  String value="v1,"+armedBounds.width()+","+armedBounds.height()+","+(area.left-armedBounds.left)+","+(area.top-armedBounds.top)+","+(area.right-armedBounds.left)+","+(area.bottom-armedBounds.top);
  getSharedPreferences("bubble-puzzle",MODE_PRIVATE).edit().putString(bubbleKey(),value).apply();
 }
 private void loadBubbleRegion(){
  if(manualVisualRoi&&visualRoi!=null&&armedBounds.contains(visualRoi))return;
  String saved=getSharedPreferences("bubble-puzzle",MODE_PRIVATE).getString(bubbleKey(),null);
  if(saved==null||saved.length()>100)return;
  try{
   String[] parts=saved.split(",",-1);if(parts.length!=7||!parts[0].equals("v1"))return;
   int width=Integer.parseInt(parts[1]),height=Integer.parseInt(parts[2]),left=Integer.parseInt(parts[3]),top=Integer.parseInt(parts[4]),right=Integer.parseInt(parts[5]),bottom=Integer.parseInt(parts[6]);
   if(width!=armedBounds.width()||height!=armedBounds.height()||left<0||top<0||right>width||bottom>height||right-left<80||bottom-top<120)return;
   visualRoi=new Rect(armedBounds.left+left,armedBounds.top+top,armedBounds.left+right,armedBounds.top+bottom);manualVisualRoi=true;
  }catch(NumberFormatException malformed){/* Keep the saved value for diagnosis; never invent coordinates. */}
 }
 private void startBubble(){
  if(playingGrid&&bubbleSession.paused()){stop("Повторная проверка Шипучки");if(!bindSelectedWindow())return;}
  if(!requireScriptController(GameScriptCatalog.Controller.BUBBLE))return;
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){note="Сначала остановите текущий режим";update();return;}
  if(!VisualGameTarget.allowed(target,getPackageName())){note="Выберите окно сторонней игры";update();return;}
  loadBubbleRegion();
  loadVisionTraining();
  if(!manualVisualRoi||visualRoi==null||!armedBounds.contains(visualRoi)){note="Шипучка: выделите всю ширину игры от верхних шаров до пушки";update();selectVisualRegion();return;}
  boardRoi=new Rect(visualRoi);saveBubbleRegion(boardRoi);bubbleSession.reset();bubbleDecisionReason="WAITING_INITIAL_BOARD";bubbleGeometry=null;
  gridMoves=gridVerified=0;gridResultVisible=gridSawAction=false;playingGrid=true;clearDiagnosticFrame();captureFrames=captureReads=captureDecisions=captureSent=captureCompleted=0;
  if(automatic())permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());
  compact(true);note="Шипучка · проверяю обычные шары и пушку";update();long epoch=gate.epoch(),generation=boardReadGeneration;
  afterPanelLayout(()->{if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playingGrid||focusPaused)return;
   if(!moveBubblePanelAway(boardRoi)){stop("Панель STOP перекрывает объекты Шипучки: безопасного места нет");return;}
   afterPanelLayout(()->{if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playingGrid||focusPaused)return;
    if(!bubblePanelOutsideActiveArea(boardRoi)){stop("PANEL_OVERLAPS_BUBBLE_ACTIVE: STOP перекрывает шары или пушку");return;}
    scheduleGrid(epoch);});});
 }
 private void bubbleStep(long epoch){
  if(epoch!=gate.epoch()||!playingGrid||selectedProfile!=9||focusPaused)return;
  captureImage(epoch,(pixels,ticket,captureMs)->{
   if(epoch!=gate.epoch()||!playingGrid||selectedProfile!=9||focusPaused)return;
   captureFrames++;Rect r=new Rect(boardRoi),panel=panelBounds();
   if(GameOverScreen.detect(pixels::getPixel,armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom,panel.left,panel.top,panel.right,panel.bottom)){
    gridResultVisible=true;bubbleSession.reset();bubbleGeometry=null;note="Экран результата · нажмите Играть снова";update();scheduleGrid(epoch);return;
   }
   gridResultVisible=false;metrics.attempt(StageMetrics.Stage.READ);long started=SystemClock.elapsedRealtimeNanos();
   BubbleVision.Read read=BubbleVision.read(pixels::getPixel,pixels.getWidth(),pixels.getHeight(),r.left,r.top,r.right,r.bottom,panel.left,panel.top,panel.right,panel.bottom,bubbleGeometry,strictVision,learnedBubbleLauncher);
   bubbleSession.visionReason(read.reason());
   captureReads++;metrics.record(StageMetrics.Stage.READ,SystemClock.elapsedRealtimeNanos()-started);
   long frameAt=SystemClock.elapsedRealtime()-Math.max(0,SystemClock.uptimeMillis()-lastShotTimestamp);
   BubbleSession.Status status=bubbleSession.observe(read.board(),frameAt,SystemClock.elapsedRealtime());
   if(status==BubbleSession.Status.PAUSED){bubbleDecisionReason="WAITING_VISUAL_RESPONSE";note="Шипучка: "+(bubbleSession.acknowledged()?"Android завершил жест; ":"нет подтверждения Android; ")+bubbleWaitMessage(bubbleSession.lastWait())+" · продолжаю наблюдение без ввода. Старт — повторная проверка";update();scheduleGrid(epoch);return;}
   if(status!=BubbleSession.Status.READY&&status!=BubbleSession.Status.VERIFIED){bubbleDecisionReason=read.usable()?"WAITING_STABLE_BOARD":"VISION_REJECTED";note=read.usable()?(bubbleSession.pending()?"Шипучка: проверяю попадание":"Шипучка: ожидаю второй устойчивый кадр"):read.reason();update();scheduleGrid(epoch);return;}
   // This witness is independent of Android's gesture callback.
   if(status==BubbleSession.Status.VERIFIED
     &&!audit(SafeJournal.Event.VERIFIED_BUBBLE,0,bubbleSession.verified())){
    stop("Не удалось записать подтверждённый выстрел");return;
   }
   bubbleGeometry=read.board();gridVerified=bubbleSession.verified();
   if(targetIsBrowser&&!browserSceneGate.observe(frameAt,read.usable())){bubbleDecisionReason="BROWSER_SCENE_GUARD";note="Шипучка: проверяю 2 стабильных кадра после изменения браузера";update();scheduleGrid(epoch);return;}
   metrics.attempt(StageMetrics.Stage.POLICY);started=SystemClock.elapsedRealtimeNanos();BubblePolicy.Shot shot=BubblePolicy.choose(bubbleGeometry);
   captureDecisions++;metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-started);
   uiStats="Шипучка · шаров "+bubbleGeometry.count()+" · выстрелов "+gridMoves+" · подтверждено "+gridVerified;
   if(shot==null||!automatic()){bubbleDecisionReason=shot==null?"NO_VERIFIABLE_TRAJECTORY":"INPUT_DISABLED";note=shot==null?"Безопасная траектория не найдена · ожидаю поле":(shot.bounces==0?"Наблюдение: найден прямой выстрел":"Наблюдение: найден один рикошет");update();scheduleGrid(epoch);return;}
   // Both stagger phases have a validated lattice, neighbor geometry,
   // BubblePolicy shot and predicted-board verifier. Do not strand a real
   // reversed lattice merely because shortRowParity==0. All normal ticket,
   // freshness, action-gate and two-frame post-ACK guards still apply.
   if(bubbleGeometry.shortRowParity==0)bubbleDecisionReason="REVERSED_STAGGER_READY";
   if(busy||!valid(ticket)||SystemClock.elapsedRealtime()-frameAt>300){bubbleDecisionReason="STALE_TICKET_OR_BUSY";note="Шипучка: жду свежий кадр для выстрела";update();scheduleGrid(epoch);return;}
   long sentBefore=captureSent;bubbleSession.sent(bubbleGeometry,shot,SystemClock.elapsedRealtime());
   final long bubbleActionId=bubbleSession.rewardEvidence().actionId();
   sendObserved(r.left+bubbleGeometry.launcherX,r.top+bubbleGeometry.launcherY,r.left+shot.aimX,r.top+shot.aimY,ticket,()->{
    if(epoch!=gate.epoch()||!playingGrid||selectedProfile!=9)return;
    if(!bubbleSession.acknowledge(bubbleActionId,SystemClock.elapsedRealtime()))return;
    note="Android завершил жест · проверяю поле";update();scheduleGrid(epoch);
   },frameAt,220);
   if(captureSent>sentBefore){bubbleDecisionReason="DISPATCHED_AWAITING_VERIFY";gridMoves++;gridSawAction=true;note=(shot.bounces==0?"Прямой выстрел ":"Один рикошет ")+gridMoves+" · ожидается удалений "+shot.removed+", падений "+shot.dropped;update();}
   else if(playingGrid){bubbleDecisionReason="GESTURE_NOT_SENT";bubbleSession.cancelUnsent();scheduleGrid(epoch);}
  });
 }
 private String bubbleWaitMessage(BubbleSession.Reason reason){
  switch(reason){
   case CELLS_MISMATCH:return "распознанное поле отличается от расчёта";
   case GEOMETRY_MISMATCH:return "геометрия поля изменилась";
   case NULL_SCENE:return "поле не распознано";
   case STALE:return "нет свежего кадра";
   case UNSTABLE:return "поле не стабилизировалось";
   default:return "игровой отклик не подтверждён";
  }
 }
 private void startGrid(){
  if(playingGrid&&gridSession.paused()){stop("Повторная проверка поля");if(!bindSelectedWindow())return;}
  GameScriptCatalog.Route script=scriptedRoute(selectedProfile);
  if(script==null||!script.controller().grid()){stop("SCRIPT_CONTROLLER_MISMATCH: сетка требует совместимого сценария");return;}
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){note="Сначала остановите текущий режим";update();return;}
  if(!VisualGameTarget.allowed(target,getPackageName())){note="Выберите окно сторонней игры";update();return;}
  loadGridConfig();if(!manualVisualRoi||visualRoi==null||!armedBounds.contains(visualRoi)){note="Область → обведите только клетки сетки "+gridConfig.rows+"×"+gridConfig.cols;update();return;}
  if(visualRoi.width()/gridConfig.cols<18||visualRoi.height()/gridConfig.rows<18){note="Клетки слишком малы: проверьте размер и выделение поля";update();return;}
  if(gridConfig.rows==gridConfig.cols&&!RegionPickerGeometry.squareBoardAspect(
      new GameViewport.Box(visualRoi.left,visualRoi.top,visualRoi.right,visualRoi.bottom),gridConfig.rows,gridConfig.cols)){
   note="AUTO_BOARD_GEOMETRY: настройте квадратную область сетки";update();return;
  }
  boardRoi=new Rect(visualRoi);saveGridRegion(boardRoi);gridPalette=null;
  String palette=getSharedPreferences("grid-puzzle",MODE_PRIVATE).getString(gridKey()+".palette",null);
  if(palette!=null)try{gridPalette=GridPuzzleVision.Palette.decode(palette);}catch(IllegalArgumentException error){note="Типы фишек повреждены · Ещё → Вернуть стандартное распознавание";update();return;}
  learningSlot=getSharedPreferences("panel",MODE_PRIVATE).getString("game_slot."+target,"default");
  try{gridGoal=GridPuzzleGoal.Color.valueOf(getSharedPreferences("grid-puzzle",MODE_PRIVATE).getString(gridKey()+".goal","ANY"));}catch(IllegalArgumentException error){gridGoal=GridPuzzleGoal.Color.ANY;}
  loadVisionTraining();
  gridAdaptiveCandidate=null;gridAdaptiveFrames=gridUnknownStreak=0;
  gridSoftRecoveries=0;
  gridSession.reset();clearRetainedGridFrame();gridUnknownReasons="none";gridReasonDetails="none";gridLastStatus="WAIT_STABLE";gridReview="Ожидаю чтение текущей сетки.";gridMoves=gridVerified=0;gridResultVisible=gridSawAction=false;playingGrid=true;clearDiagnosticFrame();captureFrames=captureReads=captureDecisions=captureSent=captureCompleted=0;
  gridPendingDecision=null;gridPendingBoard=null;gridPendingSpecial=null;
  GridOnlineLearning previousLearning=gridLearning;gridLearning=new GridOnlineLearning();
  String savedLearning=getSharedPreferences("grid-puzzle",MODE_PRIVATE).getString(gridKey()+".online-v1",null);
  if(savedLearning!=null)try{gridLearning=GridOnlineLearning.decode(savedLearning);}
  catch(IllegalArgumentException invalid){note="Статистика ходов повреждена: использую безопасную базовую стратегию";}
  String currentScope=gridKey()+"|"+gridConfig.encode()+"|"+(palette==null?"":palette);
  if(palette!=null&&currentScope.equals(gridAvoidScope))gridLearning.copyAvoidedMovesFrom(previousLearning);
  else gridAvoidScope="";
  if(automatic())permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());
  compact(true);note="Проверяю устойчивую сетку "+gridConfig.rows+"×"+gridConfig.cols;update();long epoch=gate.epoch(),generation=boardReadGeneration;
  afterPanelLayout(()->{if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playingGrid||focusPaused)return;if(!movePanelAway(boardRoi)){stop("Панель STOP закрывает сетку: безопасного места нет");return;}
   afterPanelLayout(()->{if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playingGrid||focusPaused)return;
    if(!panelOutsideRoi(boardRoi)){stop("PANEL_COVERS_ROI: панель после перемещения перекрывает сетку");return;}
    scheduleGrid(epoch);});});
 }
 /** A focus pause invalidates pending reads even when the bound session survives. */
 private void postBoardTask(long epoch,long delay,Runnable task){
  long generation=boardReadGeneration;
  handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&!focusPaused)task.run();},delay);
 }
 private void scheduleGrid(long epoch){if(playingGrid&&epoch==gate.epoch()&&!focusPaused)postBoardTask(epoch,(selectedProfile==9?bubbleSession.paused():gridSession.paused())?Math.max(1000,captureDelay()):captureDelay(),()->gridStep(epoch));}
 private void gridStep(long epoch){
  if(selectedProfile==9){bubbleStep(epoch);return;}
  if(epoch!=gate.epoch()||!playingGrid||focusPaused)return;
  captureImage(epoch,(pixels,ticket,captureMs)->{
   if(epoch!=gate.epoch()||!playingGrid)return;captureFrames++;Rect r=new Rect(boardRoi),panel=panelBounds();long now=SystemClock.elapsedRealtime();
   if(GameOverScreen.detect(pixels::getPixel,armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom,panel.left,panel.top,panel.right,panel.bottom)){
    if(!gridResultVisible&&gridSawAction)incrementGridStat("result_screens");gridResultVisible=true;gridSession.reset();gridUnknownReasons="none";note="Экран результата · нажмите Играть снова. Настройки сохранены";update();scheduleGrid(epoch);return;
   }
   gridResultVisible=false;long readNs=SystemClock.elapsedRealtimeNanos();metrics.attempt(StageMetrics.Stage.READ);
   long frameAt=SystemClock.elapsedRealtime()-Math.max(0,SystemClock.uptimeMillis()-lastShotTimestamp);
   GridPuzzleVision.Observation observation=GridPuzzleVision.detect(pixels::getPixel,r.left,r.top,r.right,r.bottom,gridConfig.rows,gridConfig.cols,panel.left,panel.top,panel.right,panel.bottom,frameAt,gridPalette,GridProfileRules.protectSkulls(selectedProfile),selectedProfile==6);
   captureReads++;metrics.record(StageMetrics.Stage.READ,SystemClock.elapsedRealtimeNanos()-readNs);
   gridUnknownReasons=observation.unknownReasonCounts();if(gridUnknownReasons.isEmpty())gridUnknownReasons="none";
   gridReasonDetails=observation.cellReasonDetails();
   int unknownCount=observation.unknownIndices().length;
   // Unknown objects are remembered across frames and sessions for heuristic
   // re-evaluation. Their memory IDs are never game-token type IDs.
   if(unknownCount>0){
    for(int index:observation.unknownIndices()){
     GridPuzzleVision.CellReason reason=observation.reason(index/gridConfig.cols,index%gridConfig.cols);
     if(reason==GridPuzzleVision.CellReason.EXCLUDED_OVERLAY
       ||reason==GridPuzzleVision.CellReason.PROTECTED_SKULL)continue;
     observeNovelAppearance(pixels,r,(index%gridConfig.cols+.5f)/gridConfig.cols,
       (index/gridConfig.cols+.5f)/gridConfig.rows,frameAt);
    }
    if(captureReads%8==0)persistVisionTraining();
   }
   // Re-learn an outdated game palette only after several independently
   // fresh and IDENTICAL full-scene reconstructions. The existing read remains
   // authoritative until this quarantine is complete.
   if(unknownCount>=2&&gridPalette!=null&&!gridSession.pending()
       &&observation.reason(0,0)!=GridPuzzleVision.CellReason.EXCLUDED_OVERLAY){
    gridUnknownStreak++;
    if(gridUnknownStreak>=3){
     GridPuzzleVision.Observation refit=GridPuzzleVision.detect(pixels::getPixel,r.left,r.top,r.right,r.bottom,
       gridConfig.rows,gridConfig.cols,panel.left,panel.top,panel.right,panel.bottom,frameAt,null,
       GridProfileRules.protectSkulls(selectedProfile),selectedProfile==6);
     if(refit.usable()&&gridAdaptiveCandidate!=null&&gridAdaptiveCandidate.usable()
       &&refit.timestampMs>gridAdaptiveCandidate.timestampMs
       &&refit.signature()==gridAdaptiveCandidate.signature()){
      gridAdaptiveFrames++;
     }else gridAdaptiveFrames=refit.usable()?1:0;
     gridAdaptiveCandidate=refit;
     if(gridAdaptiveFrames>=3){
      gridPalette=refit.palette();gridAdaptiveCandidate=null;
      gridAdaptiveFrames=gridUnknownStreak=0;gridSession.reset();
      gridPendingDecision=null;gridPendingBoard=null;gridPendingSpecial=null;
      getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit()
        .putString(gridKey()+".palette",gridPalette.encode()).apply();
      note="Палитра уточнена по трём устойчивым полным кадрам · проверяю поле заново без ввода";
      update();scheduleGrid(epoch);return;
     }
    }
   }else{gridUnknownStreak=gridAdaptiveFrames=0;gridAdaptiveCandidate=null;}
   gridReview=profileLabel()+" · "+observation.rows+"×"+observation.cols+"\nНеизвестно: "+unknownCount+"\n"+(unknownCount==0?"Все клетки распознаны.":observation.unknownSummary(observation.rows*observation.cols))+"\n\nЭто последнее чтение, а не текущее поле. Неизвестные клетки не разрешают ввод.";
   boolean partialGrid=observation.partialUsable();
   int[] observedCells=observation.cells();
   // Keep individually recognized cells; the policy treats every unknown as
   // an obstacle.  Reject a wrong screen or overlay-covered ROI as a whole.
   if(!observation.usable()&&!partialGrid)java.util.Arrays.fill(observedCells,-1);
   GridPuzzleSession.Status status=partialGrid||gridSession.pending()
     ?gridSession.observePartial(gridConfig.rows,gridConfig.cols,observedCells,observation.specialCellsMask(),frameAt,SystemClock.elapsedRealtime())
     :gridSession.observe(gridConfig.rows,gridConfig.cols,observedCells,observation.specialCellsMask(),frameAt,SystemClock.elapsedRealtime());
   gridLastStatus=status.name();
   rememberGridRefusalFrame(pixels,r,frameAt,unknownCount>0||status==GridPuzzleSession.Status.WAIT_STABLE);
   if(status==GridPuzzleSession.Status.PAUSED){
    if(gridSession.awaitingLateVerification()){
     note="Ожидаю завершения анимации · наблюдение без ввода";update();scheduleGrid(epoch);return;
    }
    if(gridPendingDecision!=null)incrementGridStat("unconfirmed");
    boolean quarantined=false;
    if(gridPendingDecision!=null&&gridSession.acknowledged()){
     if(gridSession.unchangedAtTimeout()){gridLearning.recordNoResponse(gridPendingDecision);saveGridLearning();}
     if(gridSession.unchangedAtTimeout()&&observation.usable()&&unknownCount==0&&gridPendingBoard!=null&&gridPendingSpecial!=null
       &&gridLearning.avoidUnchangedMove(gridPendingBoard,new GridPuzzle(gridConfig.rows,gridConfig.cols,observedCells),gridPendingSpecial,observation.specialCellsMask(),gridPendingDecision)){
      gridAvoidScope=gridPendingScope;quarantined=true;
     }
    }
    // No reward and no retry of the failed move. Re-prime the reader with TWO
    // new frames before trying a different, independently legal action.
    // An unacknowledged/unknown/partial gesture never reaches this path.
    if(!busy&&gridSoftRecoveries<gridScriptStallBudget()&&gridSession.restartObservationAfterUnchangedAck(quarantined)){
     gridSoftRecoveries++;gridPendingDecision=null;gridPendingBoard=null;gridPendingSpecial=null;
     android.util.Log.i("LocalPilotStop","RECOVER GRID no_response=quarantined ack=observed attempts="+gridSoftRecoveries);
     note="Ход не ответил; исключил его для этой сетки · ищу другой по новым кадрам ("+gridSoftRecoveries+"/2)";
     update();scheduleGrid(epoch);return;
    }
    gridPendingDecision=null;gridPendingBoard=null;gridPendingSpecial=null;
    note=(gridSession.acknowledged()?"Android завершил жест, но игра не подтвердила ход":"Нет подтверждения Android для жеста")+" · продолжаю наблюдение без ввода. Старт — повторная проверка";
    update();scheduleGrid(epoch);return;
   }
   if(status==GridPuzzleSession.Status.CHANGED){
    // Fail closed on a suspected palette namespace reset. A stable two-frame
    // difference alone cannot distinguish gameplay from token renumbering.
    // Do not record experience, reinforce GridOnlineLearning, or continue
    // issuing gestures until the user explicitly restarts/rebinds.
    if(gridPendingDecision!=null&&gridPendingBoard!=null
      &&gridPendingDecision.mode==GridPuzzlePolicy.Mode.SWAP_MATCH3
      &&!ExperienceStore.sharedGridPaletteIdentity(gridPendingBoard.cells(),gridSession.stableCells())){
     failStage(StageMetrics.Stage.POLICY,"GRID_PALETTE_IDENTITY_DRIFT",
       "Идентификаторы фишек после хода несовместимы с исходными. Обучение не записано; проверьте ROI и профиль, затем перепривяжите окно.");
     return;
    }
    // Only stable, palette-consistent post-gesture changes are verified.
    if(!audit(SafeJournal.Event.VERIFIED_GRID,0,gridVerified+1)){
     stop("Не удалось записать подтверждение изменения сетки");return;
    }
    gridSoftRecoveries=0;gridVerified++;incrementGridStat("visual_changes");
    if(gridPendingDecision!=null){
     // Store only the stable, visually verified transition, never raw ACK.
     if(gridPendingBoard!=null&&gridPendingDecision.mode==GridPuzzlePolicy.Mode.SWAP_MATCH3
       &&gridConfig.rows==gridConfig.cols&&(gridConfig.rows==6||gridConfig.rows==7)){
      int[] after=gridSession.stableCells(),before=gridPendingBoard.cells();
      int from=gridPendingDecision.fromRow*gridConfig.cols+gridPendingDecision.fromCol;
      int to=gridPendingDecision.toRow*gridConfig.cols+gridPendingDecision.toCol;
      if(after!=null&&!saveExample("grid"+gridConfig.rows+"-swap",before,from*before.length+to,after))return;
     }
     gridLearning.recordVerified(gridPendingDecision);saveGridLearning();
     gridPendingDecision=null;gridPendingBoard=null;gridPendingSpecial=null;
    }
   }
   if(status!=GridPuzzleSession.Status.READY&&status!=GridPuzzleSession.Status.CHANGED){
    note=observation.usable()||partialGrid
      ?(gridSession.pending()?"Проверяю подтверждённое изменение поля после жеста":"Ожидаю второй устойчивый кадр"+(partialGrid?" · частичная сетка":""))
      :"Не распознано "+unknownGridCells(observation)+" из "+(gridConfig.rows*gridConfig.cols)+" клеток · "+observation.unknownSummary(3)+" · продолжаю чтение без ввода";
    update();scheduleGrid(epoch);return;
   }
   if(targetIsBrowser&&!browserSceneGate.observe(frameAt,observation.usable())){note="Сетка: после изменения браузера нужны 2 стабильных кадра, жестов нет";update();scheduleGrid(epoch);return;}
   // The second raw observation alone cannot authorize an action on a
   // flickering partial board. Use only the two-frame common known subset.
   int[] stableCells=gridSession.stableCells();
   java.util.BitSet stableSpecial=gridSession.stableSpecialCells();
   if(stableCells==null){note="Нет подтверждённых двух кадров";update();scheduleGrid(epoch);return;}
   boolean stablePartial=false;for(int cell:stableCells)if(cell<0){stablePartial=true;break;}
   gridPalette=observation.palette();
   // Never persist palette entries learned from an incomplete frame.
   if(!stablePartial&&observation.usable())getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit()
     .putString(gridKey()+".palette",gridPalette.encode()).apply();
   metrics.attempt(StageMetrics.Stage.POLICY);long policyNs=SystemClock.elapsedRealtimeNanos();
   int targetType=GridPuzzleGoal.targetType(gridPalette,gridGoal);
   GridPuzzle board=new GridPuzzle(gridConfig.rows,gridConfig.cols,stableCells);
   GridPuzzlePolicy.Decision action=GridPuzzlePolicy.chooseAdaptive(
     board,gridMode(),gridConfig.minGroup,targetType,gridConfig.rows*gridConfig.cols,
     stableSpecial,stablePartial,gridLearning);
   captureDecisions++;metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-policyNs);
   // Bent four-cell chains are suggestions only: live gestures currently support straight paths.
   boolean shadowChain=gridMode()==GridPuzzlePolicy.Mode.TRACE_LINE
     &&GridChainShadow.findFour(board,observation.specialCellsMask())!=null;
   if(!automatic()){note="Наблюдение: сетка прочитана · "+(shadowChain?"найдена цепочка из 4 (без ввода)":action==null?"совпадений не найдено":"найден ход, фишек "+action.expectedCleared);update();scheduleGrid(epoch);return;}
   // Partial actions are legal only on the intersection: policy forbids
   // UNKNOWN and protected endpoints or predicted clears.
   if(action==null){
    // Distinguish visual/semantic exclusion from learned no-response avoidance.
    // Probe the pure baseline policy ONLY for diagnostics. It can never
    // override a rejected action or authorize a gesture.
    GridPuzzlePolicy.Decision unweighted=GridPuzzlePolicy.chooseAdaptive(
      board,gridMode(),gridConfig.minGroup,targetType,gridConfig.rows*gridConfig.cols,
      stableSpecial,stablePartial,null);
    int unknown=0;for(int cell:stableCells)if(cell<0)unknown++;
    note=(unweighted!=null?"Ход на поле есть, но память неудачных попыток исключила его":
      "Нет безопасного хода в распознанной сетке")
      +" · UNKNOWN="+unknown+" · особые/защищённые="+stableSpecial.cardinality()
      +" · ввод не выполняю";
    update();scheduleGrid(epoch);return;
   }
   if(busy||!valid(ticket)||SystemClock.elapsedRealtime()-frameAt>300){note="Жду свежий кадр для хода";update();scheduleGrid(epoch);return;}
   float x=r.left+(action.fromCol+.5f)*r.width()/gridConfig.cols,y=r.top+(action.fromRow+.5f)*r.height()/gridConfig.rows;
   float ex=r.left+(action.toCol+.5f)*r.width()/gridConfig.cols,ey=r.top+(action.toRow+.5f)*r.height()/gridConfig.rows;
   long sentBefore=captureSent;gridSession.sent(stableCells,SystemClock.elapsedRealtime(),action);
   sendObserved(x,y,ex,ey,ticket,()->{gridSession.acknowledge(SystemClock.elapsedRealtime());note="Жест доставлен · проверяю поле";update();scheduleGrid(epoch);},frameAt,action.mode==GridPuzzlePolicy.Mode.TAP_GROUP?55:160);
   if(captureSent>sentBefore){
    gridPendingDecision=action;gridPendingBoard=board;gridPendingSpecial=stableSpecial;gridPendingScope=gridKey()+"|"+gridConfig.encode()+"|"+gridPalette.encode();gridMoves++;gridSawAction=true;incrementGridStat("dispatched");
    note="Ход "+gridMoves+" · ожидается фишек "+action.expectedCleared+" · подтверждено "+gridVerified
      +" · обучение "+gridLearning.verifiedCount()+" / "+gridLearning.notConfirmedCount();
    update();
   }
   else if(playingGrid){gridPendingDecision=null;gridSession.reset();scheduleGrid(epoch);}
  });
 }
 private int unknownGridCells(GridPuzzleVision.Observation observation){int count=0;for(int type:observation.cells())if(type<0)count++;return count;}
 private void incrementGridStat(String name){android.content.SharedPreferences prefs=getSharedPreferences("grid-puzzle",MODE_PRIVATE);String key=gridKey()+"."+name;long count=prefs.getLong(key,0);prefs.edit().putLong(key,count==Long.MAX_VALUE?count:count+1).apply();}
 /** Persist only verified response statistics, scoped by target + game slot + mode. */
 private void saveGridLearning(){
  getSharedPreferences("grid-puzzle",MODE_PRIVATE).edit().putString(gridKey()+".online-v1",gridLearning.encode()).apply();
 }

 private void showCustomCalibration(Bitmap frame){
  final JumperFrameGeometry geometry=visualGeometry(frame);final int fw=frame.getWidth(),fh=frame.getHeight();
  String[] prompts=switch(captureProfile){
   case PADDLE->new String[]{"1/3 · нажмите в центре шара","2/3 · нажмите на платформу","3/3 · нажмите на разрушаемый блок"};
   case TRAFFIC->new String[]{"1/3 · нажмите на кузов своей машины","2/3 · нажмите на другую машину","3/3 · ещё одна машина; канистру не выбирайте"};
   default->new String[]{"1/3 · нажмите на птенца","2/3 · верхнее препятствие","3/3 · нижнее препятствие (или то же)"};
  };
  JumperCalibrationOverlay overlay=new JumperCalibrationOverlay(this,frame,prompts,new JumperCalibrationOverlay.Samples(){
   public void completed(int[] colors,float[] x,float[] y){
    try{
     for(int i=0;i<3;i++){x[i]=(x[i]*fw-geometry.left)/(geometry.right-geometry.left);y[i]=(y[i]*fh-geometry.top)/(geometry.bottom-geometry.top);}
     CustomVisionConfig selected=new CustomVisionConfig(colors,x,y);
     String scope=VisualGameTarget.key(target,learningSlot,captureProfile);
     customVisionRoiScope=arcadeCalibrationGeometry();
     getSharedPreferences("custom-vision",MODE_PRIVATE).edit().putString(scope,selected.encode()).putString(scope+".roi-v1",customVisionRoiScope).apply();customVision=selected;
     modelSlot=VisualGameTarget.modelSlot(learningSlot,controlMode,selected.encode());
     arcadeSceneGeneration++;jumperVisionPending=false;arcadeState=null;arcadeLastUsable=null;arcadeBefore=null;arcadePending=null;arcadeAck=false;arcadeController.reset();arcadeFeedback.reset();sceneRecovery.reset();roundOutcome.reset();persistArcadeModel(false);
     note="Настройка объектов сохранена · проверяю новые кадры";
    }catch(IllegalArgumentException error){stop("Точки должны быть внутри выбранного игрового поля · повторите настройку");}
    View old=customCalibrationOverlay;customCalibrationOverlay=null;removeOverlay(old);update();
   }
   public void cancelled(){stop("Настройка распознавания отменена");compact(false);}
  },captureProfile==ArcadeProfile.FLAPPY);
  WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT);lp.gravity=Gravity.TOP|Gravity.LEFT;
  try{wm.addView(overlay,lp);customCalibrationOverlay=overlay;compact(true);note="Выберите 3 объекта на замороженном кадре";update();}
  catch(RuntimeException error){if(!frame.isRecycled())frame.recycle();stop("Не удалось открыть настройку объектов");}
 }

 private void showServiceDialog(AlertDialog dialog){
  boolean waitForGesture=busy;stop("Диагностика: STOP");
  dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
  dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
  Runnable show=()->{try{dialog.show();}catch(RuntimeException error){note="Не удалось открыть диагностику";update();}};
  if(waitForGesture)gestureHandler.postDelayed(show,150);else show.run();
 }

 private JumperVision.ColorProfile loadJumperColors(String packageName){
  android.content.SharedPreferences prefs=getSharedPreferences("jumper-vision",MODE_PRIVATE);
  String prefix=VisualGameTarget.key(packageName,learningSlot,ArcadeProfile.ARI)+".";
  if(!prefs.contains(prefix+"player")&&VisualGameTarget.legacyMarket(packageName)&&learningSlot.equals("default"))prefix=packageName+".";
  int p=prefs.getInt(prefix+"player",-1),platform=prefs.getInt(prefix+"platform",-1),hazard=prefs.getInt(prefix+"hazard",-1);
  if(p<0||platform<0||hazard<0)return null;
  try{return new JumperVision.ColorProfile(p,platform,hazard);}catch(IllegalArgumentException error){return null;}
 }

 private void startJumperCalibration(){
  if(captureProfile!=ArcadeProfile.ARI){note="Трёхцветная калибровка предназначена для Прыгуна Ари";update();return;}
  if(!playingJumper||!jumperCaptureReady){note="Запустите Прыгун Ари, затем откройте калибровку";update();return;}
  if(busy){note="Дождитесь подтверждения текущего касания";update();return;}
  if(jumperCalibrationOverlay!=null||jumperCalibrationPending)return;
  jumperCalibrationPending=true;note="Ожидаю кадр для калибровки · нажмите Ари, платформу и шип";update();
 }

 private void showJumperCalibration(Bitmap frame){
  if(jumperCalibrationOverlay!=null){frame.recycle();return;}
  JumperCalibrationOverlay overlay=new JumperCalibrationOverlay(this,frame,new JumperCalibrationOverlay.Listener(){
   @Override public void completed(int player,int platform,int hazard){
    View old=jumperCalibrationOverlay;jumperCalibrationOverlay=null;removeOverlay(old);
    jumperColorProfile=new JumperVision.ColorProfile(player,platform,hazard);
    String prefix=VisualGameTarget.key(target,learningSlot,ArcadeProfile.ARI)+".";
    getSharedPreferences("jumper-vision",MODE_PRIVATE).edit().putInt(prefix+"player",player)
      .putInt(prefix+"platform",platform).putInt(prefix+"hazard",hazard).apply();
    sceneRecovery.reset();jumperState=null;jumperTracking.reset();jumperAwaitingVerification=false;
    jumperLastActionMs=SystemClock.elapsedRealtime();
    if(automatic())permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());
    note="Калибровка сохранена локально · проверяю распознавание";update();
   }
   @Override public void cancelled(){View old=jumperCalibrationOverlay;jumperCalibrationOverlay=null;removeOverlay(old);stop("STOP во время калибровки");}
  });
  WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT);
  lp.gravity=Gravity.TOP|Gravity.LEFT;
  try{wm.addView(overlay,lp);jumperCalibrationOverlay=overlay;compact(true);}
  catch(RuntimeException error){if(!frame.isRecycled())frame.recycle();stop("Не удалось открыть калибровку");}
 }

 public boolean captureConsentMayClose(long id){return captureStartup.consentMayClose(id);}
 public boolean captureSessionActive(long id){return playingJumper&&captureStartup.active(id);}
 public boolean onCaptureConsentGranted(long id){
  if(!captureStartup.move(id,CaptureStartup.Stage.CONSENT,CaptureStartup.Stage.SERVICE,SystemClock.elapsedRealtime()))return false;
  handler.post(()->{if(captureSessionActive(id)){note="2/5 · Разрешение получено, запускаю службу захвата";update();}});return true;
 }
 public void onCaptureStartupError(long id,String reason,String type){
  handler.post(()->{if(!captureSessionActive(id))return;captureStartup.error(id,type);failStage(StageMetrics.Stage.CAPTURE,CaptureStartup.errorCode(type),reason);});
 }
 private void watchCaptureStartup(long id){handler.postDelayed(()->{
  if(!captureSessionActive(id)||!captureStartup.waiting(id))return;String error=captureStartup.timeout(id,SystemClock.elapsedRealtime());
  if(error!=null){onCaptureStartupError(id,"Захват не запустился. Нажмите профиль игры для повторной попытки",error);return;}
  note="Ожидание разрешения захвата / готовности первого кадра…";update();watchCaptureStartup(id);
 },500);}
 public void onJumperCaptureReady(long id,int width,int height){Runnable ready=()->{
  if(!captureStartup.move(id,CaptureStartup.Stage.SERVICE,CaptureStartup.Stage.FIRST_FRAME,SystemClock.elapsedRealtime()))return;
  if(!playingJumper){stopService(new Intent(this,JumperCaptureService.class));return;}
  CrashDiagnostics.phase("CAPTURE_READY");
  jumperDisplayWidth=width;jumperDisplayHeight=height;
  jumperConsentPending=true;jumperCaptureReady=true;jumperLastFrameMs=SystemClock.elapsedRealtime();
  arcadeCaptureReadyAt=jumperLastFrameMs;

  note="3/5 · Служба запущена, ожидаю первый кадр · "+captureProfile.label;update();
  watchArcadeCapture(gate.epoch());
 };if(Looper.myLooper()==Looper.getMainLooper())ready.run();else handler.post(ready);}

 public void onJumperCaptureDenied(long id,String reason){onCaptureStartupError(id,reason,"CONSENT_DENIED");}
 public void onJumperCaptureLost(long id,String reason){onCaptureStartupError(id,reason,"CAPTURE_LOST");}
 public void stopJumperFromNotification(long id){handler.post(()->{if(captureSessionActive(id))stop("STOP из уведомления Android",false);});}

 /** Takes ownership of each frame; frames are discarded immediately when the analyzer is busy. */
 public void onCapturePacing(long id,long accepted,long skipped,long throttled,long unwanted,long invalidClock){if(id>0&&id==captureSession){captureAcceptedFrames=accepted;captureSkippedFrames=skipped;captureSkippedThrottle=throttled;captureSkippedUnwanted=unwanted;captureSkippedClock=invalidClock;}}
 public boolean wantsJumperFrame(long id){synchronized(jumperFrameLock){return id>0&&id==captureSession&&playingJumper&&jumperCaptureReady&&!focusPaused&&!jumperVisionPending&&jumperQueuedFrames.isEmpty();}}
 public void onJumperFrame(long id,Bitmap frame,long timestampMs){
  if(frame==null)return;
  synchronized(jumperFrameLock){
   if(!captureSessionActive(id)||!jumperCaptureReady){if(!frame.isRecycled())frame.recycle();return;}
   // Keep only the newest waiting frame. Removed callbacks check ownership before access.
   if(!jumperQueuedFrames.isEmpty()){Bitmap oldest=jumperQueuedFrames.poll();if(oldest!=null&&!oldest.isRecycled())oldest.recycle();}
   jumperQueuedFrames.add(frame);
  }
  boolean posted=handler.post(()->{
   synchronized(jumperFrameLock){if(!jumperQueuedFrames.remove(frame))return;}
   if(!captureSessionActive(id)||focusPaused||timestampMs<focusRecoveredAt){if(!frame.isRecycled())frame.recycle();return;}
   try{
   if(captureStartup.move(id,CaptureStartup.Stage.FIRST_FRAME,CaptureStartup.Stage.RUNNING,SystemClock.elapsedRealtime())){note="4/5 · Кадр получен, запускаю распознавание";update();}
   captureFrames++;
   if(customCalibrationOverlay!=null){frame.recycle();return;}
   try{resolveVisualRegion(frame);}catch(RuntimeException error){/* Preserve full window when optional crop is unavailable. */}
   if(customVision!=null&&!customCalibrationPending&&customCalibrationOverlay==null){
    Rect sampleRoi=visualBounds();
    if(!CalibrationGeometryScope.matches(customVisionRoiScope,armedBounds.width(),armedBounds.height(),
       sampleRoi.left-armedBounds.left,sampleRoi.top-armedBounds.top,
       sampleRoi.right-armedBounds.left,sampleRoi.bottom-armedBounds.top)){
     frame.recycle();stop("Калибровка другого размера или области · выделите игровое поле и настройте цвета заново");return;
    }
   }
   rememberDiagnosticFrame(frame,timestampMs);
   jumperLastFrameMs=Math.max(jumperLastFrameMs,timestampMs);
   if(customCalibrationPending){if(!valid(gate.offer(SystemClock.elapsedRealtime()))){if(!waitForCaptureTarget(SystemClock.elapsedRealtime())&&!deferFocus(invalidReason(gate.offer(SystemClock.elapsedRealtime()))))stop("Вернитесь в выбранное окно для настройки");frame.recycle();return;}customCalibrationPending=false;showCustomCalibration(frame);return;}
   if(holdResultScreen(frame,timestampMs)){frame.recycle();return;}
   if(captureProfile!=ArcadeProfile.ARI){analyzeArcadeFrame(frame,timestampMs);return;}
   if(jumperCalibrationOverlay!=null){frame.recycle();return;}
   if(jumperCalibrationPending){jumperCalibrationPending=false;showJumperCalibration(frame);return;}
   if(!playingJumper||!jumperCaptureReady||jumperVisionPending){frame.recycle();return;}
   long epoch=gate.epoch(),scene=arcadeSceneGeneration;
   try{jumperFrameGeometry=visualGeometry(frame);}
   catch(IllegalArgumentException error){frame.recycle();stop("Размер кадра не соответствует окну игры");return;}
   JumperFrameGeometry geometry=jumperFrameGeometry;Rect excludedScreen=panelBounds();
   int excludedLeft=geometry.toFrameX(excludedScreen.left),excludedTop=geometry.toFrameY(excludedScreen.top);
   int excludedRight=geometry.toFrameX(excludedScreen.right),excludedBottom=geometry.toFrameY(excludedScreen.bottom);
   JumperState previous=jumperTracking.previous(timestampMs);SceneRecovery.Pass recoveryPass=sceneRecovery.pass();JumperVision.ColorProfile colors=jumperColorProfile;jumperVisionPending=true;long started=SystemClock.elapsedRealtimeNanos();
   try{visionTask=visionWorker.submit(()->{
    JumperState detected=null;VisionV2Core.Frame frameEvidence=null;RuntimeException failure=null;
    try{int width=frame.getWidth();int[] pixels=visionPixels(frame);
     frameEvidence=observeVisionV2((x,y)->pixels[y*width+x],width,frame.getHeight(),
      geometry.left,geometry.top,geometry.right,geometry.bottom,
      excludedLeft,excludedTop,excludedRight,excludedBottom,timestampMs,epoch,1);
     detected=JumperVision.detectRecovering((x,y)->pixels[y*width+x],width,frame.getHeight(),
      geometry.left,geometry.top,geometry.right,geometry.bottom,excludedLeft,excludedTop,excludedRight,excludedBottom,
      timestampMs,previous,colors,recoveryPass);}
    catch(RuntimeException|OutOfMemoryError error){failure=error instanceof RuntimeException?(RuntimeException)error:new IllegalStateException("VISION_OUT_OF_MEMORY");}
    finally{if(!frame.isRecycled())frame.recycle();}
    JumperState result=detected;VisionV2Core.Frame evidence=frameEvidence;RuntimeException error=failure;
    handler.post(()->{if(scene==arcadeSceneGeneration)finishJumperFrame(epoch,timestampMs,started,result,evidence,error);else if(epoch==gate.epoch())jumperVisionPending=false;});
   });}catch(RuntimeException error){jumperVisionPending=false;if(!frame.isRecycled())frame.recycle();failStage(StageMetrics.Stage.READ,"VISION_WORKER_UNAVAILABLE","Не удалось запустить распознавание");}
   }catch(RuntimeException|OutOfMemoryError error){if(!frame.isRecycled())frame.recycle();CrashDiagnostics.phase(ProcessExitMetadata.frameFailurePhase(error));stop("Ошибка обработки кадра · захват остановлен. Откройте диагностику для проверки");}
  });
  if(!posted){boolean removed;synchronized(jumperFrameLock){removed=jumperQueuedFrames.remove(frame);}if(removed&&!frame.isRecycled())frame.recycle();}
 }

 public String captureProfileLabel(){return captureProfile.label;}

 private boolean holdResultScreen(Bitmap frame,long timestamp){
  long now=SystemClock.elapsedRealtime();
  if(timestamp>now||now-timestamp>300||!valid(gate.offer(now)))return false;
  // Result dialogs can extend beyond a manually selected playfield.
  JumperFrameGeometry g=new JumperFrameGeometry(frame.getWidth(),frame.getHeight(),jumperDisplayWidth,jumperDisplayHeight,armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom,true);Rect p=panelBounds();
  if(!GameOverScreen.detect(frame::getPixel,g.left,g.top,g.right,g.bottom,g.toFrameX(p.left),g.toFrameY(p.top),g.toFrameX(p.right),g.toFrameY(p.bottom)))return false;
  jumperConsentPending=false;
  if(roundOutcome.result(timestamp))persistArcadeModel(true);
  arcadeSceneGeneration++;jumperVisionPending=false;
  arcadeController.nextRound();arcadeFeedback.reset();arcadeLastUsable=null;arcadeState=null;arcadePending=null;arcadeBefore=null;arcadeAck=false;
  jumperState=null;jumperTracking.reset();jumperFeedback.reset();jumperProgressGuard.reset();jumperAwaitingVerification=false;jumperResponsePaused=false;jumperResponseFailures=0;sceneRecovery.reset();arcadeRoundSeen=false;
  note="Экран результата · нажмите Играть снова. Захват и модель сохранены";update();return true;
 }

 private void watchArcadeCapture(long epoch){
  handler.postDelayed(()->{
   if(epoch!=gate.epoch()||!playingJumper||!jumperCaptureReady)return;
   if(!unlocked()){stop("Устройство заблокировано — STOP");return;}
   if(captureStartup.waiting(captureSession)){watchArcadeCapture(epoch);return;}
   long now=SystemClock.elapsedRealtime();
   if(now-jumperLastFrameMs>700){if(captureProfile==ArcadeProfile.ARI)advanceJumperFeedback(null,now);else advanceArcadeFeedback(null,now);}
   if(now-jumperLastFrameMs>1800){
    // MediaProjection may emit no frames for an unchanged result screen.
    // Keep the projection; never synthesize frames or issue input on old pixels.
    note=roundOutcome.waitingForReplay()?"Раунд завершён · нажмите Играть снова. Захват сохранён":"Нет свежего кадра · ввод приостановлен, ожидаю обновления экрана";update();watchArcadeCapture(epoch);return;
   }
   watchArcadeCapture(epoch);
  },600);
 }

 private void showArcadeDiagnostics(){
  ArcadeObservation s=arcadeState;
  String text=s==null?"Запустите профиль на открытой игровой сцене.\n"+captureStartup.report():
    (captureProfile==ArcadeProfile.TRAFFIC?"Машины: "+s.obstacles.size()+" · канистры: "+s.collectibles.size():"Объекты: "+s.obstacles.size())
    +" · уверенность "+String.format(java.util.Locale.ROOT,"%.2f",s.confidence)
    +"\nИгрок: "+(s.player==null?"не найден":Math.round(s.player.x()*100)+"% × "+Math.round(s.player.y()*100)+"%")
    +"\nСкорость Y: "+String.format(java.util.Locale.ROOT,"%.2f",s.vy)
    +"\nПодтверждено ответов на ввод: "+arcadeVerified
    +"\nОжидается ответ: "+(arcadePending!=null)
    +"\nЭто зрительная стратегия; игровой рекорд требует отдельной проверки.";
  showServiceDialog(new AlertDialog.Builder(this).setTitle(captureProfile.label+" · диагностика")
    .setMessage(text).setPositiveButton("Понятно",null).create());
 }

 private void analyzeArcadeFrame(Bitmap frame,long timestampMs){
  if(!playingJumper||!jumperCaptureReady||jumperVisionPending){frame.recycle();return;}
  long epoch=gate.epoch(),scene=arcadeSceneGeneration;ArcadeProfile profile=captureProfile;CustomVisionConfig calibration=customVision;
  final JumperFrameGeometry geometry;
  try{geometry=visualGeometry(frame);}
  catch(IllegalArgumentException error){frame.recycle();stop("Размер кадра не соответствует окну игры");return;}
  // Traffic retains only its appearance hint across a missed scene. The detector
  // independently rejects old coordinates/velocity after 500 ms.
  Rect excluded=panelBounds();ArcadeObservation previous=arcadeLastUsable!=null&&arcadeLastUsable.profile==profile&&timestampMs>arcadeLastUsable.timestampMs&&(profile==ArcadeProfile.TRAFFIC||timestampMs-arcadeLastUsable.timestampMs<=500)?arcadeLastUsable:null;SceneRecovery.Pass recoveryPass=sceneRecovery.pass();
  int el=geometry.toFrameX(excluded.left),et=geometry.toFrameY(excluded.top);
  int er=geometry.toFrameX(excluded.right),eb=geometry.toFrameY(excluded.bottom);
  jumperVisionPending=true;long started=SystemClock.elapsedRealtimeNanos();
  try{visionTask=visionWorker.submit(()->{
   ArcadeObservation detected=null;VisionV2Core.Frame frameEvidence=null;RuntimeException failure=null;
   try{int width=frame.getWidth();int[] pixels=visionPixels(frame);
    frameEvidence=observeVisionV2((x,y)->pixels[y*width+x],width,frame.getHeight(),
      geometry.left,geometry.top,geometry.right,geometry.bottom,
      el,et,er,eb,timestampMs,epoch,1);
    detected=calibration==null?ArcadeVision.detectRecovering(profile,(x,y)->pixels[y*width+x],width,frame.getHeight(),
     geometry.left,geometry.top,geometry.right,geometry.bottom,el,et,er,eb,timestampMs,previous,recoveryPass)
     :CustomArcadeVision.detect(profile,(x,y)->pixels[y*width+x],geometry.left,geometry.top,geometry.right,geometry.bottom,el,et,er,eb,timestampMs,previous,calibration);}
   catch(RuntimeException|OutOfMemoryError error){failure=error instanceof RuntimeException?(RuntimeException)error:new IllegalStateException("VISION_OUT_OF_MEMORY");}
   finally{if(!frame.isRecycled())frame.recycle();}
   ArcadeObservation result=detected;VisionV2Core.Frame evidence=frameEvidence;RuntimeException error=failure;
   handler.post(()->{if(scene==arcadeSceneGeneration)finishArcadeFrame(epoch,timestampMs,started,geometry,result,evidence,error);else if(epoch==gate.epoch())jumperVisionPending=false;});
  });}catch(RuntimeException error){jumperVisionPending=false;frame.recycle();failStage(StageMetrics.Stage.READ,"ARCADE_WORKER_UNAVAILABLE","Распознавание не запущено");}
 }

 private void finishArcadeFrame(long epoch,long timestampMs,long started,JumperFrameGeometry geometry,
   ArcadeObservation observation,VisionV2Core.Frame evidence,RuntimeException error){
  if(epoch!=gate.epoch()||!playingJumper)return;
  jumperVisionPending=false;captureReads++;metrics.attempt(StageMetrics.Stage.READ);
  if(error!=null){failStage(StageMetrics.Stage.READ,"ARCADE_FRAME_REJECTED","Кадр не соответствует профилю");return;}
  metrics.record(StageMetrics.Stage.READ,SystemClock.elapsedRealtimeNanos()-started);
  long now=SystemClock.elapsedRealtime();jumperLastFrameMs=timestampMs;
  visionV2Snapshot=evidence;
  if(evidence==null||!evidence.ready()){
   advanceArcadeFeedback(null,now);
   note="Vision V2 · "+(evidence==null?"нет пикселей":evidence.diagnostics())
     +" · ожидаю последовательное наблюдение без ввода";update();return;
  }
  if(timestampMs>now||now-timestampMs>300){advanceArcadeFeedback(null,now);note="Пропускаю устаревший кадр";update();return;}
  ActionGate.Ticket ticket=gate.offer(now);
  if(!valid(ticket)){
   if(waitForCaptureTarget(now)||deferFocus(invalidReason(ticket)))return;
   stop("Окно игры изменилось — STOP");return;
  }
  jumperConsentPending=false;
  arcadeState=observation;
  if(observation!=null&&observation.terminal){
   sceneRecovery.reset();arcadeController.nextRound();arcadeFeedback.reset();arcadeLastUsable=null;arcadeRoundSeen=false;arcadePending=null;arcadeBefore=null;arcadeAck=false;arcadeState=null;
   note="Раунд завершён · нажмите «Играть снова» в игре. Захват и настройка сохранены";update();return;
  }
  if(observation!=null&&observation.usable()){arcadeLastUsable=observation;roundOutcome.game(timestampMs);}
  // Always update temporal physics, including while a previous Android gesture is in flight.
  ArcadePolicy.Decision predictive=observation!=null&&observation.usable()?arcadeController.decide(observation,now):null;
  if(visionTraining){
   if(observation!=null&&observation.usable())visionTrainingFrames++;
   if(visionTrainingFrames%10==0&&visionTrainingFrames>0)persistVisionTraining();
   note="Обучение "+captureProfile.label+" · кадров "+visionTrainingFrames
    +" · измеренная физика "+arcadeController.model()
    +" · осталось "+Math.max(0,(visionTrainingUntil-now+999)/1000)+" с";
   update();return; // Regardless of readiness, this session cannot send gestures.
  }
  if(!sceneRecovery.observe(observation!=null&&observation.usable(),timestampMs)){
   advanceArcadeFeedback(null,now);
   if(sceneRecovery.selectionRequired()){note="Сцена пока не распознана · продолжаю наблюдение без ввода. Проверьте профиль и область";update();return;}
   String missing=observation==null?"кадр":observation.player==null?(captureProfile==ArcadeProfile.PADDLE?"красный шар":"персонаж"):observation.control==null?"корзина":"поле";
   note=captureProfile.label+" · "+sceneRecovery.status()+(observation!=null&&observation.usable()?"":" · проверяю: "+missing);update();return;
  }
  arcadeRoundSeen=true;captureStartup.recognized(captureSession,now);

  boolean temporal=captureProfile==ArcadeProfile.TRAFFIC||captureProfile==ArcadeProfile.FLAPPY||captureProfile==ArcadeProfile.PADDLE;
  if(temporal){
   ArcadeFeedback.State feedback=advanceArcadeFeedback(observation,now);
   if(feedback==ArcadeFeedback.State.PAUSED){note="Нет видимого ответа на 3 касания · захват сохранён. Нажмите Старт для повторной проверки";update();return;}
   if(feedback==ArcadeFeedback.State.WAITING){note="Измеряю ответ на касание · прогноз обновляется";update();return;}
   if(busy)return;
  }else{
   if(arcadePending!=null){
    if(!arcadeAck){update();return;}
    if(timestampMs<=arcadePendingAt||!ArcadePolicy.response(arcadePending,arcadeBefore,observation)){
     if(now-arcadePendingAt>ArcadePolicy.responseTimeout(captureProfile)){failStage(StageMetrics.Stage.POLICY,"ARCADE_NO_RESPONSE","Сцена найдена, но игра не подтвердила движение после касания");return;}
     note="Проверяю реакцию игры…";update();return;
    }
    if(!audit(SafeJournal.Event.VERIFIED_ARCADE,0,arcadeVerified+1)){
     stop("Не удалось записать подтверждение реакции аркады");return;
    }
    arcadeVerified++;arcadePending=null;arcadeBefore=null;arcadeAck=false;
   }
   if(busy||now-arcadeLastAction<ArcadePolicy.interval(captureProfile))return;
  }
  if(targetIsBrowser&&!browserSceneGate.observe(timestampMs,observation!=null&&observation.usable())){note="Аркада: подтверждаю браузерную сцену · без ввода";update();return;}
  metrics.attempt(StageMetrics.Stage.POLICY);long policyStarted=SystemClock.elapsedRealtimeNanos();
  captureDecisions++;
  ArcadePolicy.Decision action=predictive==null?ArcadePolicy.next(observation):predictive;
  metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-policyStarted);
  uiStats=captureProfile.label+(captureProfile==ArcadeProfile.TRAFFIC
    ?" · машины "+observation.obstacles.size()+" · топливо "+observation.collectibles.size()
    :" · объекты "+observation.obstacles.size())+" · ответов "+arcadeVerified;
  note="5/5 · "+action.reason;update();if(!action.sendsInput())return;
  if(timestampMs>now||now-timestampMs>ActionGate.TTL_MS){
   // Observation expired BEFORE dispatch; skip it and wait for a fresh frame.
   // No previous ActionGate ticket is reused and no gesture is authorized.
   metrics.failure(StageMetrics.Stage.CAPTURE,"ARCADE_FRAME_STALE");
   note="Аркада: кадр устарел · пропускаю жест, ожидаю свежий";update();return;
  }
  ArcadeControls.Gesture gesture=ArcadeControls.map(action,observation,controlMode);
  float x=geometry.toScreenX(geometry.left+(geometry.right-geometry.left)*gesture.toX());
  float y=geometry.toScreenY(geometry.top+(geometry.bottom-geometry.top)*gesture.toY());
  arcadeBefore=observation;arcadePending=action;arcadePendingAt=now;arcadeLastAction=now;arcadeAck=false;
  float fromX=geometry.toScreenX(geometry.left+(geometry.right-geometry.left)*gesture.fromX());
  float fromY=geometry.toScreenY(geometry.top+(geometry.bottom-geometry.top)*gesture.fromY());
  final long feedbackToken=temporal?arcadeFeedback.dispatched(action,observation,now):0;
  long sentBefore=captureSent;
  sendObserved(fromX,fromY,x,y,ticket,()->{
   if(temporal&&!arcadeFeedback.acknowledge(feedbackToken))return;
   arcadeAck=true;note="Android завершил касание · проверяю игру";update();
  },timestampMs,gesture.durationMs());
  if(captureSent==sentBefore&&playingJumper){if(temporal)arcadeFeedback.cancel(feedbackToken);arcadePending=null;arcadeBefore=null;arcadeAck=false;}
  if(captureSent>sentBefore){long actual=SystemClock.elapsedRealtime();arcadePendingAt=actual;if(temporal)arcadeFeedback.started(feedbackToken,actual);arcadeController.actionDispatched(action,actual);}
 }

 private ArcadeFeedback.State advanceArcadeFeedback(ArcadeObservation observation,long now){
  long verifiedBefore=arcadeFeedback.verified();ArcadeFeedback.State feedback=arcadeFeedback.observe(observation,now);
  if(arcadeFeedback.verified()>verifiedBefore){
   if(!audit(SafeJournal.Event.VERIFIED_ARCADE,0,arcadeVerified+1)){
    stop("Не удалось записать подтверждение реакции аркады");
    return ArcadeFeedback.State.PAUSED;
   }
   arcadeController.observeGesture(arcadePending,arcadeBefore,observation);
   persistNeuralModel();persistArcadeModel(false);arcadeVerified++;
  }
  // The first missed visual response after applying simulator weights revokes
  // this game's promoted model. This never converts Android ACK into reward.
  if(captureProfile==ArcadeProfile.PADDLE&&arcadeController.paddleTransferActive()
    &&(feedback==ArcadeFeedback.State.RETRY||feedback==ArcadeFeedback.State.PAUSED)){
   arcadeController.disablePaddleTransfer();
   try{
    if(arcadeLearning==null)throw new java.io.IOException("model store unavailable");
    arcadeLearning.disablePaddleTransfer(target,modelSlot);
    learningStatus="Обученная модель отключена: игровой кадр не подтвердил движение платформы";
   }catch(java.io.IOException error){
    stop("Не удалось сохранить откат обученной модели · STOP");return ArcadeFeedback.State.PAUSED;
   }
  }
  if((feedback==ArcadeFeedback.State.RETRY||feedback==ArcadeFeedback.State.PAUSED)
     &&arcadePending!=null&&arcadeAck&&observation!=null
     &&visionV2Snapshot!=null&&visionV2Snapshot.ready()
     &&observation.timestampMs>arcadePendingAt
     &&arcadeController.learnObservedNonresponse(arcadeBefore,arcadePending,observation,true)){
   persistNeuralModel(); // observed nonresponse, never ACK alone
  }
  if(arcadeFeedback.verified()>verifiedBefore||feedback==ArcadeFeedback.State.RETRY||feedback==ArcadeFeedback.State.PAUSED){
   if(arcadePending!=null&&feedback!=ArcadeFeedback.State.READY)metrics.failure(StageMetrics.Stage.POLICY,"VISUAL_RESPONSE_RETRY");
   arcadePending=null;arcadeBefore=null;arcadeAck=false;
  }
  return feedback;
 }
 private JumperFeedback.State advanceJumperFeedback(JumperState observation,long now){
  JumperFeedback.State feedback=jumperFeedback.observe(observation,now);
  if(feedback==JumperFeedback.State.VERIFIED){
   if(!audit(SafeJournal.Event.VERIFIED_ARCADE,0,arcadeVerified+1)){
    stop("Не удалось записать подтверждение движения Ари");
    return JumperFeedback.State.PAUSED;
   }
   jumperAwaitingVerification=false;jumperResponseFailures=0;arcadeVerified++;
   JumperPolicy.learn(true);persistArcadeModel(false);note="Движение подтверждено · "+jumperPendingAction;
  }
  if(feedback==JumperFeedback.State.SCENE_PROGRESS){jumperAwaitingVerification=false;jumperResponseFailures=0;jumperResponsePaused=false;note="Камера движется у края · продолжаю наблюдение без оценки касания";}
  if(feedback==JumperFeedback.State.RETRY||feedback==JumperFeedback.State.PAUSED){
   if(jumperAwaitingVerification){
    jumperAwaitingVerification=false;jumperResponseFailures++;
    if(jumperFeedback.failedWithAck()){JumperPolicy.learn(false);persistArcadeModel(false);}
    metrics.failure(StageMetrics.Stage.POLICY,"ARI_VISUAL_RESPONSE_RETRY");
   }
   jumperResponsePaused=feedback==JumperFeedback.State.PAUSED;
  }
  return feedback;
 }

 private void finishJumperFrame(long epoch,long timestampMs,long started,JumperState state,VisionV2Core.Frame evidence,RuntimeException error){
  if(epoch!=gate.epoch()||!playingJumper)return;
  jumperVisionPending=false;captureReads++;metrics.attempt(StageMetrics.Stage.READ);
  if(error!=null){metrics.failure(StageMetrics.Stage.READ,"JUMPER_FRAME_REJECTED");failStage(StageMetrics.Stage.READ,"JUMPER_FRAME_REJECTED","Кадр не соответствует игровому полю");return;}
  metrics.record(StageMetrics.Stage.READ,SystemClock.elapsedRealtimeNanos()-started);
  long now=SystemClock.elapsedRealtime();jumperLastFrameMs=timestampMs;
  visionV2Snapshot=evidence;
  if(evidence==null||!evidence.ready()){
   advanceJumperFeedback(null,now);
   note="Vision V2 · "+(evidence==null?"нет пикселей":evidence.diagnostics())
     +" · ожидаю последовательное наблюдение без ввода";update();return;
  }
  if(timestampMs>now||now-timestampMs>300){advanceJumperFeedback(null,now);note="Пропускаю устаревший кадр";update();return;}
  ActionGate.Ticket ticket=gate.offer(now);
  if(!valid(ticket)){
   if(waitForCaptureTarget(now)||deferFocus(invalidReason(ticket)))return;
   stop("Окно игры изменилось — STOP");return;
  }
  jumperConsentPending=false;
  jumperState=state;jumperTracking.observe(state);
  if(visionTraining){
   if(state!=null&&state.usable())visionTrainingFrames++;
   note="Обучение Ари · кадров "+visionTrainingFrames+" · обнаружено платформ "
    +(state==null?0:state.platforms.size())+" · осталось "
    +Math.max(0,(visionTrainingUntil-now+999)/1000)+" с · ввод выключен";
   update();return;
  }
  if(!sceneRecovery.observe(state!=null&&state.usable(),timestampMs)){
   advanceJumperFeedback(null,now);
   if(sceneRecovery.selectionRequired()){note="Ари пока не распознан · продолжаю наблюдение без ввода. Проверьте профиль и область";update();return;}
   note="Ари · "+sceneRecovery.status()+"\nИгрок: "+(state!=null&&state.player!=null?"найден":"не найден")+" · платформы: "+(state==null?0:state.platforms.size())+"\nЕсли область неверна: Область → Выделить";update();return;
  }
  arcadeRoundSeen=true;captureStartup.recognized(captureSession,now);

  roundOutcome.game(timestampMs);
  if(jumperResponsePaused){note=jumperProgressGuard.repeatedSteers()>=4?"Ари: четыре движения без подъёма · остановка повторов. Нажмите Старт":"Ари: нет ответа на 3 касания · захват сохранён. Нажмите Старт";update();return;}
  JumperFeedback.State feedback=advanceJumperFeedback(state,now);
   if(!jumperProgressGuard.observe(state,feedback==JumperFeedback.State.VERIFIED)){
    jumperResponsePaused=true;
    metrics.failure(StageMetrics.Stage.POLICY,"ARI_NO_VERTICAL_PROGRESS");
    note="Ари: повторяет боковые прыжки без вертикального прогресса · ввод остановлен";
    update();return;
   }
  if(feedback==JumperFeedback.State.PAUSED){note="Ари: нет видимого ответа на 3 касания · нажмите Старт";update();return;}
  if(feedback==JumperFeedback.State.WAITING){note="Проверяю направление касания…";update();return;}
  if(targetIsBrowser&&!browserSceneGate.observe(timestampMs,state!=null&&state.usable())){note="Ари: перепроверяю сцену браузера · без ввода";update();return;}
  if(busy||now-jumperLastActionMs<180){update();return;}
  captureDecisions++;
  JumperPolicy.Action action=JumperPolicy.nextAction(state);
  // Shadow comparison sees actual fresh vision but NEVER changes dispatched action.
  JumperWeightShadow.Review weightShadow=JumperWeightShadow.review(state,jumperProgressGuard.repeatedSteers());
  uiStats="Ари "+Math.round(state.player.centerX())+"×"+Math.round(state.player.centerY())
    +" · платформы "+state.platforms.size()+" · шипы "+state.hazards.size()+" · "+action
    +" · "+weightShadow.status();
  if(action==JumperPolicy.Action.WAIT){note="Наблюдаю за прыжком";update();return;}
  JumperFrameGeometry geometry=jumperFrameGeometry;
  if(geometry==null){failStage(StageMetrics.Stage.POLICY,"FRAME_GEOMETRY_MISSING","Нет соответствия координат кадра");return;}
  ArcadeControls.Gesture gesture=ArcadeControls.map(new ArcadePolicy.Decision(action==JumperPolicy.Action.TAP_LEFT?ArcadePolicy.Action.LEFT:ArcadePolicy.Action.RIGHT,action==JumperPolicy.Action.TAP_LEFT?.25f:.75f,.56f,"Прыгун",120),null,controlMode);
  float x=geometry.toScreenX(geometry.left+(geometry.right-geometry.left)*gesture.toX());
  float y=geometry.toScreenY(geometry.top+(geometry.bottom-geometry.top)*.56f);
  float fromX=geometry.toScreenX(geometry.left+(geometry.right-geometry.left)*gesture.fromX());
  if(panelBounds().contains((int)x,(int)y)){failStage(StageMetrics.Stage.POLICY,"JUMPER_TAP_OVERLAY","Переместите панель STOP от зоны управления");return;}
  if(timestampMs>now||now-timestampMs>ActionGate.TTL_MS){
   metrics.failure(StageMetrics.Stage.CAPTURE,"JUMPER_FRAME_STALE");
   note="Ари: кадр устарел · без касания, ожидаю следующий";update();return;
  }
  jumperPendingAction=action;jumperPendingStartX=state.player.centerX();jumperPendingActionMs=now;
  jumperLastActionMs=now;jumperAwaitingVerification=true;
  long policyStart=SystemClock.elapsedRealtimeNanos();metrics.attempt(StageMetrics.Stage.POLICY);
  metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-policyStart);
  note="Касание "+action+" · проверю движение Ари";update();
  long sentBefore=captureSent;
  long feedbackToken=jumperFeedback.dispatched(action,state,now);
  sendObserved(fromX,y,x,y,ticket,()->{if(!jumperFeedback.acknowledge(feedbackToken))return;note="Android завершил касание · ожидаю новый кадр";update();},timestampMs,gesture.durationMs());
  if(captureSent==sentBefore){jumperFeedback.cancel(feedbackToken);jumperAwaitingVerification=false;}
  else{jumperPendingActionMs=SystemClock.elapsedRealtime();jumperFeedback.started(feedbackToken,jumperPendingActionMs);}
 }
 private void send(float x,float y,float ex,float ey,ActionGate.Ticket ticket,Runnable done){sendObserved(x,y,ex,ey,ticket,done,-1);}
 private void sendObserved(float x,float y,float ex,float ey,ActionGate.Ticket ticket,Runnable done,long frameAt){sendObserved(x,y,ex,ey,ticket,done,frameAt,50);}
 private void sendObserved(float x,float y,float ex,float ey,ActionGate.Ticket ticket,Runnable done,long frameAt,int holdMs){
  // Absolute no-input guarantee for manual, arcade and board-game paths.
  if(visionTraining){note="Обучение: касания запрещены · только чтение";update();return;}
  metrics.attempt(StageMetrics.Stage.ANDROID_ACK);
  if(busy){metrics.failure(StageMetrics.Stage.ANDROID_ACK,"EXECUTOR_BUSY");note="Исполнитель занят";update();return;}String rejection=invalidReason(ticket);if(rejection!=null){if(deferFocus(rejection))return;failStage(StageMetrics.Stage.ANDROID_ACK,rejection,"Привяжите текущее окно заново; ввод не отправлен");return;}
  if(!armedBounds.contains((int)x,(int)y)||!armedBounds.contains((int)ex,(int)ey)){failStage(StageMetrics.Stage.ANDROID_ACK,"OUTSIDE_WINDOW","Жест вне окна");return;}
  if(panel==null||!panel.isShown()){failStage(StageMetrics.Stage.ANDROID_ACK,"STOP_PANEL_MISSING","Нет панели Stop");return;}int[] panelXY=new int[2];panel.getLocationOnScreen(panelXY);Rect panelRect=new Rect(panelXY[0],panelXY[1],panelXY[0]+panel.getWidth(),panelXY[1]+panel.getHeight());
  Rect pathRect=new Rect((int)Math.min(x,ex)-2,(int)Math.min(y,ey)-2,(int)Math.max(x,ex)+3,(int)Math.max(y,ey)+3);
  if(Rect.intersects(panelRect,pathRect)){failStage(StageMetrics.Stage.ANDROID_ACK,"PANEL_OVERLAP","Панель перекрывает жест: передвиньте её");return;}
  if(targetIsBrowser&&browserSceneGate.quarantined()){note="Браузерная игра не подтверждена · жест не отправлен";update();return;}
  if(!permit.allows(gate.epoch(),SystemClock.elapsedRealtime())){failStage(StageMetrics.Stage.ANDROID_ACK,"PERMIT_REQUIRED","Сначала явно разрешите ввод");return;}
  if(journal==null){failStage(StageMetrics.Stage.ANDROID_ACK,"JOURNAL_UNAVAILABLE","Журнал недоступен — ввода нет");return;}final long gestureId=journal.nextRequest();if(!audit(SafeJournal.Event.PROPOSED,gestureId,0)){failStage(StageMetrics.Stage.ANDROID_ACK,"JOURNAL_WRITE_FAILED","Ошибка журнала — ввода нет");return;}
  if(frameAt>=0&&(SystemClock.elapsedRealtime()<frameAt||SystemClock.elapsedRealtime()-frameAt>300)){metrics.failure(StageMetrics.Stage.CAPTURE,"STALE_BEFORE_DISPATCH");note="Кадр устарел при подготовке жеста · жду свежий";update();return;}
  String dispatchRejection=invalidReason(ticket);if(dispatchRejection!=null){if(deferFocus(dispatchRejection))return;failStage(StageMetrics.Stage.ANDROID_ACK,dispatchRejection,"Контекст изменился до отправки");return;}
  if(!gate.consume(ticket,SystemClock.elapsedRealtime(),target,ticket.window,armedBounds.width(),armedBounds.height())||!permit.consume(gate.epoch(),SystemClock.elapsedRealtime())){failStage(StageMetrics.Stage.ANDROID_ACK,"PERMIT_EXPIRED","Разрешение истекло/уже использовано");return;}
  Path path=new Path();path.moveTo(x,y);if(x!=ex||y!=ey)path.lineTo(ex,ey);
  int duration=frameAt<0&&(x!=ex||y!=ey||Build.VERSION.SDK_INT<=30)?120:Math.max(40,Math.min(240,holdMs));
  lastGestureContext="epoch="+gate.epoch()+" from="+Math.round(x)+","+Math.round(y)+" to="+Math.round(ex)+","+Math.round(ey)+" hold_ms="+duration;
  GestureDescription gesture=new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,duration)).build();
  if(frameAt>=0)arcadeDispatchFrameAge=SystemClock.elapsedRealtime()-frameAt;
  final long dispatchedNs=SystemClock.elapsedRealtimeNanos();long epoch=gate.epoch();
  final long flight=gestureFlight.begin(SystemClock.elapsedRealtime());busy=true;note="Отправка";update();
  try{boolean accepted=dispatchGesture(gesture,new GestureResultCallback(){
   @Override public void onCompleted(GestureDescription g){if(expireGesture(flight,epoch)||!gestureFlight.complete(flight))return;metrics.record(StageMetrics.Stage.ANDROID_ACK,SystemClock.elapsedRealtimeNanos()-dispatchedNs);busy=false;if((playingJumper||playingGrid)&&epoch==gate.epoch())captureCompleted++;if(!auditAt(SafeJournal.Event.ANDROID_COMPLETED,gestureId,0,epoch)){stop("Ошибка записи ACK");return;}if(epoch!=gate.epoch()){update();return;}String completionRejection=invalidReason(ticket,true);if(completionRejection!=null){if(deferFocus(completionRejection))return;failStage(StageMetrics.Stage.ANDROID_ACK,completionRejection,"Контекст изменился после жеста");return;}note="Android завершил жест; игровой исход не проверен";update();if(done!=null)done.run();}
   @Override public void onCancelled(GestureDescription g){if(expireGesture(flight,epoch)||!gestureFlight.complete(flight))return;metrics.cancelled(StageMetrics.Stage.ANDROID_ACK);busy=false;auditAt(SafeJournal.Event.ANDROID_CANCELLED,gestureId,0,epoch);if(epoch==gate.epoch())stop("Android отменил жест");else update();}
  // The default callback runs directly on the service main thread. A second
  // Handler hop could put an already delivered ACK behind its watchdog after
  // a slow framework window query. The watchdog still has its own Handler.
  },null);
  if(accepted){
   dispatchedInputs++;
   if((playingJumper||playingGrid)&&epoch==gate.epoch())captureSent++;
   // Separate handler survives STOP, so a missing callback cannot leave busy=true forever.
   gestureHandler.postDelayed(()->expireGesture(flight,epoch),GestureFlight.TIMEOUT_MS);
  }else{gestureFlight.complete(flight);busy=false;audit(SafeJournal.Event.REJECTED,gestureId,0);failStage(StageMetrics.Stage.ANDROID_ACK,"DISPATCH_REJECTED","Android отклонил жест");}
  }catch(RuntimeException e){gestureFlight.complete(flight);busy=false;failStage(StageMetrics.Stage.ANDROID_ACK,"DISPATCH_FAILED","Ошибка отправки жеста");}
 }
 private boolean expireGesture(long flight,long epoch){
  if(!gestureFlight.timeout(flight,SystemClock.elapsedRealtime()))return false;
  busy=false;if(epoch==gate.epoch())failStage(StageMetrics.Stage.ANDROID_ACK,"ACK_TIMEOUT","Android не сообщил результат жеста за 3 секунды");else update();return true;
 }
 /** Explicit test button authorizes only the marked target in our own DemoActivity. */
 public void startTouchCheck(){
  if(busy){note="Дождитесь завершения текущего жеста";update();return;}
  stop("Ожидаю окно теста касаний");showPanel();
  awaitTouchCheck(gate.epoch(),SystemClock.uptimeMillis()+2000);
 }
 private void awaitTouchCheck(long epoch,long until){
  if(epoch!=gate.epoch()||destroying)return;
  AccessibilityNodeInfo root=appRoot();int window=-1;Rect bounds=null;
  try{
   if(root!=null){
    if(!getPackageName().equals(String.valueOf(root.getPackageName()))){note="Откройте тест касаний LocalPilot";update();return;}
    if(demoScore(root)>=0){window=root.getWindowId();bounds=windowBounds(root);}
   }
  }finally{if(root!=null)root.recycle();}
  if(window>=0&&bounds!=null&&!bounds.isEmpty()){
   arm();
   if(gate.matches(getPackageName(),window,bounds.width(),bounds.height())&&bounds.equals(armedBounds)){
    permit.grantSession(gate.epoch(),SystemClock.elapsedRealtime());
    if(layout!=null){layout.x=Math.max(0,armedBounds.right-dp(160));layout.y=armedBounds.top+dp(4);}
    startDemo();return;
   }
   // A second Binder observation may already belong to a replacement window.
   stop("Ожидаю устойчивое окно теста касаний");epoch=gate.epoch();
  }
  if(SystemClock.uptimeMillis()>=until){note="Не дождался окна теста касаний · откройте его и повторите";update();return;}
  note="Ожидаю границы окна теста касаний · ввод выключен";update();
  final long waitingEpoch=epoch;
  handler.postDelayed(()->awaitTouchCheck(waitingEpoch,until),100);
 }
 private void startDemo(){if(busy||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid||captureBusy)return;if(!permit.allows(gate.epoch(),SystemClock.elapsedRealtime())){note="Для демо сначала разрешите ввод";update();return;}if(!gate.armed()||!getPackageName().equals(target)){note="Сначала привяжите нашу тестовую игру";update();return;}autoLeft=10;demoVerified=0;deadline=SystemClock.elapsedRealtime()+60000;long epoch=gate.epoch();compact(true);handler.postDelayed(()->{if(epoch==gate.epoch()&&(autoLeft>0||busy)){stop("Демо: лимит 60 секунд; нет завершения серии");compact(false);}},60000);afterPanelLayout(()->demoStep(epoch));}
 private void afterPanelLayout(Runnable action){if(panel==null)return;View view=panel;view.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){public boolean onPreDraw(){if(view.getViewTreeObserver().isAlive())view.getViewTreeObserver().removeOnPreDrawListener(this);view.postOnAnimation(()->view.postOnAnimation(()->handler.postDelayed(action,80)));return true;}});view.requestLayout();view.invalidate();}
 private AccessibilityNodeInfo findTarget(AccessibilityNodeInfo n){if(n==null)return null;if("LOCALPILOT_DEMO_TARGET".equals(String.valueOf(n.getContentDescription()))&&n.isVisibleToUser()&&n.isClickable())return n;for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo f=findTarget(n.getChild(i));if(f!=null)return f;}return null;}
 private int demoScore(AccessibilityNodeInfo node){
  if(node==null)return -1;
  String marker=String.valueOf(node.getContentDescription());
  if(marker.startsWith("LOCALPILOT_DEMO_SCORE:")){
   if(!node.refresh())return -1;
   marker=String.valueOf(node.getContentDescription());
   if(!marker.startsWith("LOCALPILOT_DEMO_SCORE:"))return -1;
   try{return Integer.parseInt(marker.substring("LOCALPILOT_DEMO_SCORE:".length()));}catch(NumberFormatException error){return -1;}
  }
  for(int i=0;i<node.getChildCount();i++){
   AccessibilityNodeInfo child=node.getChild(i);if(child==null)continue;
   try{int score=demoScore(child);if(score>=0)return score;}finally{child.recycle();}
  }
  return -1;
 }
 private void demoStep(long epoch){
  if(epoch!=gate.epoch()||autoLeft<=0)return;
  if(SystemClock.elapsedRealtime()>deadline){stop("Демо: лимит 60 секунд");compact(false);return;}
  AccessibilityNodeInfo root=appRoot(),node=null;
  try{
   if(root==null||!getPackageName().equals(String.valueOf(root.getPackageName()))){stop("Демо: другая программа");compact(false);return;}
   node=findTarget(root);
   if(node==null||!node.refresh()||!node.isVisibleToUser()||!node.isClickable()
      ||!"LOCALPILOT_DEMO_TARGET".equals(String.valueOf(node.getContentDescription()))){stop("Демо: нет свежей подтверждённой цели");compact(false);return;}
   int before=demoScore(root);
   if(before<0){stop("Демо: не читается счёт тестовой игры");compact(false);return;}
   Rect bounds=new Rect();node.getBoundsInScreen(bounds);
   // Accessibility taps as short as 50 ms can be ACKed without delivering
   // ACTION_UP to the target on Android 16. The isolated Demo control uses
   // a deliberate 120 ms press. Real game-specific gesture profiles are unchanged.
   sendObserved(bounds.centerX(),bounds.centerY(),bounds.centerX(),bounds.centerY(),
    gate.offer(SystemClock.elapsedRealtime()),
    ()->verifyDemoTouch(epoch,before,SystemClock.elapsedRealtime()+2000),-1,120);
  }finally{if(node!=null&&node!=root)node.recycle();if(root!=null)root.recycle();}
 }
 private void verifyDemoTouch(long epoch,int before,long until){
  if(epoch!=gate.epoch()||autoLeft<=0)return;
  ActionGate.Ticket fresh=gate.offer(SystemClock.elapsedRealtime());
  if(!valid(fresh)){stop("Демо: окно изменилось при проверке касания");compact(false);return;}
  AccessibilityNodeInfo root=appRoot();int score;
  try{score=demoScore(root);}finally{if(root!=null)root.recycle();}
  if(score==before+1){
   autoLeft--;demoVerified=10-autoLeft;uiStats="Демо: подтверждено "+(10-autoLeft)+"/10 касаний";
   if(autoLeft==0){stop("Демо завершено: подтверждено 10 касаний");compact(false);}
   else{note="Касание подтверждено счётом · осталось "+autoLeft;update();handler.postDelayed(()->demoStep(epoch),300);}
   return;
  }
  if(score>before+1){stop("Демо: счёт изменился больше чем на одно касание");compact(false);return;}
  if(SystemClock.elapsedRealtime()>=until){failStage(StageMetrics.Stage.ANDROID_ACK,"DEMO_NO_TOUCH_RESPONSE","Android завершил жест, но счёт цели не вырос");return;}
  handler.postDelayed(()->verifyDemoTouch(epoch,before,until),100);
 }


 private void compact(boolean on){if(panel==null)return;panelCompact=on;for(int i=0;i<panel.getChildCount();i++){View child=panel.getChildAt(i);child.setVisibility(child==miniBar?(on?View.VISIBLE:View.GONE):(on?View.GONE:View.VISIBLE));}panel.setPadding(on?0:8,on?0:4,on?0:8,on?0:4);panel.setBackgroundColor(on?0x8C202830:0xA6202830);if(layout!=null){layout.width=dp(on?160:240);updatePanelLayout();}}
 private Rect panelBounds(){if(panel==null||consentPanelDetached)return new Rect();int[] p=new int[2];panel.getLocationOnScreen(p);return new Rect(p[0],p[1],p[0]+panel.getWidth(),p[1]+panel.getHeight());}
 /** Actual Android executor's immutable snapshot for the Harness environment view. */
 public record HarnessAndroidState(String packageName,String profile,boolean windowArmed,
   boolean capturing,long frames,long verifiedResponses,String lastStopReason) {}
 public HarnessAndroidState harnessEnvironmentState(){
  boolean running=playingJumper||playingGrid||playing2048||playingMini;
  long confirmed=playingGrid?gridVerified:playingJumper?arcadeVerified:-1;
  return new HarnessAndroidState(target,profileLabel(),gate.armed(),running,
    captureFrames,confirmed,lastStopReason);
 }
 /** Read-only projection for the existing single Harness Console; grants no input. */
 public String installedGameReadiness(String selectedPackage){
  if(selectedPackage==null||selectedPackage.isEmpty())return "Игра не выбрана.";
  if(!VisualGameTarget.allowed(selectedPackage,getPackageName()))return "Выбрано запрещённое системное приложение: STOP";
  if(!gate.armed()||!selectedPackage.equals(target))return "Ожидается привязка окна выбранной игры через PilotService.";
  int saved=getSharedPreferences("game-profiles",MODE_PRIVATE).getInt(profileChoiceKey(selectedPackage),-1);
  InstalledGameRoute.State state=InstalledGameRoute.inspect(getPackageName(),selectedPackage,target,saved,
    targetIsBrowser,browserProfileConfirmed&&profileChoiceKey(target).equals(confirmedProfileScope));
  if(state!=InstalledGameRoute.State.PROFILE_CONFIGURED)return InstalledGameRoute.explanation(state);
  if(playingJumper)return "Захват запущен · "+captureProfile.label+
    " · кадров "+captureFrames+" · подтверждённых реакций "+arcadeVerified+
    ". Жест разрешён только после проверки свежего кадра.";
  if(playingGrid||playing2048||playingMini)return "Игровой профиль запущен · кадров "+captureFrames+
    " · проверенных ответов "+(playingGrid?gridVerified:playing2048?captureCompleted:miniMoves)+
    ". Android ACK не является доказательством движения.";
  return "Профиль назначен · игра не запущена. Нажмите Старт на панели; затем нужен свежий кадр.";
 }
 /** Existing Android STOP, also reachable from the single Harness Console. */
 public void stopFromHarness(){stop("DASHBOARD_USER_STOP_ANDROID",false);}
 /** Choosing an installed game prepares observation only; it never grants input. */
 public void selectInstalledTarget(String packageName,String label){
  stop("Открываю выбранную игру; ввод выключен");showPanel();
  browserProfileConfirmed=false;confirmedProfileScope="";
  if(packageName==null||packageName.isEmpty()){note="Выберите стороннюю игру";update();return;}
  targetLabel=label==null?applicationLabel(packageName):label;
  long epoch=gate.epoch();awaitInstalledTarget(packageName,label,epoch,SystemClock.elapsedRealtime()+10000,-1,null);
 }
 private void awaitInstalledTarget(String expected,String label,long epoch,long until,int seenWindow,Rect seenBounds){
  if(epoch!=gate.epoch())return;
  AccessibilityNodeInfo root=appRoot();int window=-1;Rect bounds=null;
  try{if(root!=null&&unlocked()&&expected.equals(String.valueOf(root.getPackageName()))){window=root.getWindowId();bounds=windowBounds(root);}}
  finally{if(root!=null)root.recycle();}
  if(bounds!=null&&window==seenWindow&&bounds.equals(seenBounds)){
   arm();if(gate.armed()){
    if(!gate.matches(expected,window,bounds.width(),bounds.height())||!bounds.equals(armedBounds)){
     stop("Окно изменилось во время выбора игры; привяжите нужное окно заново");return;
    }
    // One real Android pipeline. A launchable app is not yet a supported game:
    // do not start the previous game's controller or guess NFS touch controls.
    int saved=getSharedPreferences("game-profiles",MODE_PRIVATE).getInt(profileChoiceKey(expected),-1);
    InstalledGameRoute.State route=InstalledGameRoute.inspect(getPackageName(),expected,target,
      saved,targetIsBrowser,browserProfileConfirmed&&profileChoiceKey(expected).equals(confirmedProfileScope));
    if(route!=InstalledGameRoute.State.PROFILE_CONFIGURED){
     permit.revoke();
     note="Игра выбрана: "+label+" · "+InstalledGameRoute.explanation(route);update();return;
    }
    note="Игра выбрана: "+label+" · профиль сохранён, проверяю сцену перед вводом";update();
    if(automatic())startPickedProfile();
   }
   return;
  }
  if(SystemClock.elapsedRealtime()>=until){stop("Не дождался окна игры. Откройте её и нажмите «Окно»");return;}
  note="Жду окно выбранной игры: "+label;update();final int nextWindow=window;final Rect nextBounds=bounds;
  handler.postDelayed(()->awaitInstalledTarget(expected,label,epoch,until,nextWindow,nextBounds),250);
 }
 private void startAutomaticGame(){
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){note="Сначала остановите текущий режим";update();return;}
  arm();if(!gate.armed())return;selectedProfile=4;startBoundDiscovery(gate.epoch());
 }
 private void startPickedProfile(){if(!getPackageName().equals(target))startSelected();else startBoundDiscovery(gate.epoch());}
 private void startBoundDiscovery(long epoch){permit.revoke();boardSearch.reset();discoveringBoard=true;compact(true);long generation=boardReadGeneration;afterPanelLayout(()->{if(generation==boardReadGeneration&&!focusPaused)findAutomaticBoard(epoch,SystemClock.elapsedRealtime()+1500);});}
 private void findAutomaticBoard(long epoch,long until){
  if(epoch!=gate.epoch()||!discoveringBoard||focusPaused)return;if(!valid(gate.offer(SystemClock.elapsedRealtime()))){if(deferFocus(invalidReason(gate.offer(SystemClock.elapsedRealtime()))))return;stop("Автопоиск: активное окно изменилось");return;}
  java.util.List<BoardSelection.Candidate> candidates=new java.util.ArrayList<>();AccessibilityNodeInfo root=appRoot();
  try{if(root!=null&&getPackageName().equals(target))collectBoardNodes(root,candidates,0,new int[]{512});}
  catch(RuntimeException error){stop("Автопоиск: разметка окна недоступна");return;}
  finally{if(root!=null)root.recycle();}
  if(!candidates.isEmpty()){
   try{prepareAutomaticBoard(BoardSelection.choose(candidates,armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom),epoch);}
   catch(BoardSelection.SelectionFailure error){stop(error.code+": "+error.getMessage());}return;
  }
  if(getPackageName().equals(target)&&SystemClock.elapsedRealtime()<until){postBoardTask(epoch,150,()->findAutomaticBoard(epoch,until));return;}
  // External games have no trusted virtual-board marker. Only the strict 2048 palette
  // is supported here; unsupported or ambiguous images must not start a controller.
  discoveringBoard=true;boardRoi=new Rect(armedBounds);note="Ищу поле стандартной 2048 по изображению…";update();
  captureImage(epoch,(pixels,t,ms)->locatePixelBoard(pixels,epoch));
 }
 /** Worker owns a bounded immutable pixel copy; screenshot buffers stay on the callback. */
 private void locatePixelBoard(Bitmap pixels,long epoch){
  metrics.attempt(StageMetrics.Stage.READ);int w=pixels.getWidth(),h=pixels.getHeight();
  if((long)w*h>8000000){failStage(StageMetrics.Stage.READ,"AUTO_FRAME_TOO_LARGE","Для этого разрешения выберите поле вручную");return;}
  final int[] frame;try{frame=new int[w*h];pixels.getPixels(frame,0,w,0,0,w,h);}catch(RuntimeException error){failStage(StageMetrics.Stage.READ,"AUTO_PIXEL_COPY_FAILED","Не удалось прочитать кадр");return;}
  final Rect window=new Rect(armedBounds),excluded=panelBounds();final long request=++visionRequest;visionPending=true;long started=SystemClock.elapsedRealtimeNanos();
  try{visionTask=visionWorker.submit(()->{
   try{
    BoardSelection.Candidate selected=PixelBoardLocator.find((x,y)->frame[y*w+x],w,h,window.left,window.top,window.right,window.bottom,excluded.left,excluded.top,excluded.right,excluded.bottom);
    long elapsed=SystemClock.elapsedRealtimeNanos()-started;
    handler.post(()->{if(!visionPending||request!=visionRequest||epoch!=gate.epoch())return;visionPending=false;visionTask=null;metrics.record(StageMetrics.Stage.READ,elapsed);
     long signature=PixelBoardLocator.sceneSignature((x,y)->frame[y*w+x],selected.left,selected.top,selected.right,selected.bottom,excluded.left,excluded.top,excluded.right,excluded.bottom);
     if(boardSearch.observe(selected,lastShotTimestamp,signature)){prepareAutomaticBoard(selected,epoch);return;}
     note="Автополе найдено · проверяю устойчивость следующим кадром";update();retryAutomaticBoard(epoch);});
   }catch(java.util.concurrent.CancellationException cancelled){/* Stop/timeout records cancellation on the main thread. */}
   catch(RuntimeException error){handler.post(()->{if(!visionPending||request!=visionRequest||epoch!=gate.epoch())return;visionPending=false;visionTask=null;String code=error instanceof BoardSelection.SelectionFailure?((BoardSelection.SelectionFailure)error).code:"AUTO_BOARD_FAILED";if("AUTO_BOARD_MISSING".equals(code)){
     long signature=PixelBoardLocator.sceneSignature((x,y)->frame[y*w+x],window.left,window.top,window.right,window.bottom,excluded.left,excluded.top,excluded.right,excluded.bottom);
     boardSearch.observe(null,lastShotTimestamp,signature);
     if(boardSearch.missingFrames()==3)metrics.failure(StageMetrics.Stage.READ,code);
     note=boardSearch.missingFrames()<3?"Проверяю анимацию/перекрытие поля…":"Searching · поле перекрыто или не найдено. Калибровка сохранена";update();retryAutomaticBoard(epoch);return;
    }failStage(StageMetrics.Stage.READ,code,"Поле не подтверждено. Выберите поле вручную; для другой игры нужен её профиль.");});}
  });}catch(RuntimeException error){visionPending=false;visionTask=null;failStage(StageMetrics.Stage.READ,"AUTO_WORKER_UNAVAILABLE","Автопоиск недоступен");return;}
  handler.postDelayed(()->{if(visionPending&&request==visionRequest&&epoch==gate.epoch()){visionPending=false;visionRequest++;if(visionTask!=null)visionTask.cancel(true);visionTask=null;failStage(StageMetrics.Stage.READ,"AUTO_BOARD_TIMEOUT","Автопоиск превысил 3 секунды; выберите поле вручную");}},3000);
 }
 private void retryAutomaticBoard(long epoch){
  postBoardTask(epoch,Math.max(captureDelay(),boardSearch.missingFrames()>=3?1000:0),()->{if(discoveringBoard&&!captureBusy&&!visionPending)captureImage(epoch,(pixels,t,ms)->locatePixelBoard(pixels,epoch));});
 }
 private void collectBoardNodes(AccessibilityNodeInfo node,java.util.List<BoardSelection.Candidate> out,int depth,int[] remaining){
  if(depth>32||--remaining[0]<0)throw new IllegalStateException("tree limit");
  String marker=String.valueOf(node.getContentDescription());
  if(node.isVisibleToUser()&&BoardSelection.knownMarker(marker)){Rect r=new Rect();node.getBoundsInScreen(r);out.add(new BoardSelection.Candidate(marker,r.left,r.top,r.right,r.bottom));}
  for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child==null)continue;try{collectBoardNodes(child,out,depth+1,remaining);}finally{child.recycle();}}
 }
 private void prepareAutomaticBoard(BoardSelection.Candidate selected,long epoch){
  final long generation=boardReadGeneration;
  if(epoch!=gate.epoch()||focusPaused)return;discoveringBoard=true;boardRoi=new Rect(selected.left,selected.top,selected.right,selected.bottom);compact(true);
  afterPanelLayout(()->{
   if(epoch!=gate.epoch()||generation!=boardReadGeneration||focusPaused)return;if(!movePanelAway(boardRoi)){stop("Панель не помещается вне поля: поверните телефон или передвиньте её");return;}
   afterPanelLayout(()->{if(epoch!=gate.epoch()||generation!=boardReadGeneration||focusPaused)return;
    if(!panelOutsideRoi(boardRoi)){stop("PANEL_COVERS_ROI: панель после перемещения закрыла найденное поле");return;}
    discoveringBoard=false;uiStats="Автополе: "+selected.profile+" · "+boardRoi.width()+"×"+boardRoi.height();if(selected.profile==BoardSelection.Profile.GAME_2048)start2048();else startMini(selected.profile==BoardSelection.Profile.TTT?0:1);});
  });
 }
 /** Dock a measured compact STOP panel outside the ROI; fail if no safe place exists. */
 private boolean movePanelAway(Rect roi){return movePanelAway(roi,armedBounds);}
 private boolean movePanelAway(Rect roi,Rect safeBounds){
  if(roi==null||roi.isEmpty()||panel==null||layout==null||wm==null||consentPanelDetached||safeBounds==null||safeBounds.isEmpty())return false;
  Rect current=panelBounds();if(current.isEmpty())return false;
  Point size=new Point();wm.getDefaultDisplay().getRealSize(size);
  int insetLeft=0,insetTop=dp(24),insetRight=0,insetBottom=dp(24);
  WindowInsets insets=panel.getRootWindowInsets();
  if(insets!=null){
   android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
   insetLeft=bars.left;insetTop=bars.top;insetRight=bars.right;insetBottom=bars.bottom;
  }
  Rect safe=new Rect(Math.max(insetLeft,safeBounds.left),Math.max(insetTop,safeBounds.top),
    Math.min(size.x-insetRight,safeBounds.right),Math.min(size.y-insetBottom,safeBounds.bottom));
  if(safe.isEmpty())return false;
  PanelDocking.Area placement=PanelDocking.choose(
    new PanelDocking.Area(safe.left,safe.top,safe.right,safe.bottom),
    new PanelDocking.Area(current.left,current.top,current.right,current.bottom),
    new PanelDocking.Area(roi.left,roi.top,roi.right,roi.bottom),dp(8));
  if(placement==null)return false;
  int oldX=layout.x,oldY=layout.y;
  layout.x+=placement.left-current.left;
  layout.y+=placement.top-current.top;
  if(updatePanelLayout())return true;
  if(layout!=null){layout.x=oldX;layout.y=oldY;}
  return false;
 }
 /** WindowManager may clamp/resize panel after updateViewLayout: verify the actual layout. */
 private BubblePanelSafety.Area safetyArea(Rect rect){
  return new BubblePanelSafety.Area(rect.left,rect.top,rect.right,rect.bottom);
 }
 private boolean bubblePanelOutsideActiveArea(Rect roi){
  Rect p=panelBounds();return roi!=null&&!roi.isEmpty()&&!p.isEmpty()
    &&!BubblePanelSafety.blocks(safetyArea(roi),safetyArea(p));
 }
 private boolean panelOccludesCapture(Rect roi){
  if(playingGrid&&selectedProfile==9)return !bubblePanelOutsideActiveArea(roi);
  return Rect.intersects(panelBounds(),roi);
 }
 private boolean moveBubblePanelAway(Rect roi){return moveBubblePanelAway(roi,armedBounds);}
 /** A stopped-epoch rebind uses the newly verified window, not stale armedBounds. */
 private boolean moveBubblePanelAway(Rect roi,Rect safeBounds){
  if(roi==null||roi.isEmpty()||panel==null||layout==null||wm==null
    ||consentPanelDetached||safeBounds==null||safeBounds.isEmpty())return false;
  Rect current=panelBounds();if(current.isEmpty())return false;
  Point size=new Point();wm.getDefaultDisplay().getRealSize(size);
  int pad=dp(8);
  Rect safe=new Rect(Math.max(0,safeBounds.left),Math.max(dp(24),safeBounds.top),
    Math.min(size.x,safeBounds.right),Math.min(size.y-dp(24),safeBounds.bottom));
  if(safe.isEmpty())return false;
  BubblePanelSafety.Area candidate=BubblePanelSafety.dock(
    safetyArea(safe),safetyArea(roi),safetyArea(current),pad);
  if(candidate==null)return false;
  int beforeX=layout.x,beforeY=layout.y;
  layout.x+=candidate.left()-current.left;
  layout.y+=candidate.top()-current.top;
  if(updatePanelLayout())return true;
  if(layout!=null){layout.x=beforeX;layout.y=beforeY;}
  return false;
 }
 /** Read-only check of the actual WindowManager panel after rebind docking. */
 private boolean rebindPanelClear(Rect roi,boolean bubbleProfile){
  Rect measured=panelBounds();
  return roi!=null&&!roi.isEmpty()&&!measured.isEmpty()
    &&BubblePanelSafety.panelClearForRebind(safetyArea(roi),safetyArea(measured),bubbleProfile);
 }
 private boolean panelOutsideRoi(Rect roi){
  Rect measured=panelBounds();
  return roi!=null&&!roi.isEmpty()&&!measured.isEmpty()&&!Rect.intersects(measured,roi);
 }
 private boolean captureEnabled(){return playing2048||playingMini||discoveringBoard||playingGrid;}
 private void selectBoard(){
  if(busy||captureBusy||discoveringBoard||playing2048||playingMini||playingJumper||playingGrid||autoLeft>0||!gate.armed()){note="Сначала привяжите неподвижное окно";update();return;}
  long epoch=gate.epoch();compact(true);final float[] start={0,0};final RectF box=new RectF();
  picker=new View(this){Paint p=new Paint(3);@Override protected void onDraw(Canvas c){c.drawColor(0x55102030);p.setColor(Color.WHITE);p.setTextSize(dp(15));c.drawText("Обведите квадрат игрового поля. Вверху — отмена",dp(8),dp(35),p);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(4);c.drawRect(box,p);p.setStyle(Paint.Style.FILL);}
   @Override public boolean onTouchEvent(MotionEvent e){if(e.getAction()==MotionEvent.ACTION_DOWN){start[0]=e.getRawX();start[1]=e.getRawY();return true;}if(e.getAction()==MotionEvent.ACTION_MOVE||e.getAction()==MotionEvent.ACTION_UP){box.set(Math.min(start[0],e.getRawX()),Math.min(start[1],e.getRawY()),Math.max(start[0],e.getRawX()),Math.max(start[1],e.getRawY()));invalidate();if(e.getAction()==MotionEvent.ACTION_UP){Rect selected=new Rect();box.round(selected);if(picker!=null){wm.removeView(picker);picker=null;}compact(false);if(epoch!=gate.epoch())return true;if(start[1]<dp(65)||!armedBounds.contains(selected)||selected.width()<160||Math.abs(selected.width()-selected.height())>selected.width()*.08){note="Выделение отменено/поле не квадратное";update();return true;}boardRoi=selected;note="Поле выбрано. Выберите авторежим игры";update();}return true;}return true;}};
  WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);lp.gravity=Gravity.TOP|Gravity.LEFT;wm.addView(picker,lp);
  handler.postDelayed(()->{if(picker!=null&&epoch==gate.epoch())stop("Выделение: таймаут");},30000);
 }
 private interface BoardResult {void ready(Board2048 board,ActionGate.Ticket ticket,long captureMs);}
 private interface ImageResult {void ready(Bitmap bitmap,ActionGate.Ticket ticket,long captureMs);}
 private void retryBoardRead(long epoch,BoardResult result,String reason){
  if(epoch!=gate.epoch()||!playing2048)return;
  boardReadMisses=Math.min(1000000,boardReadMisses+1);
  if(boardReadMisses==3)metrics.failure(StageMetrics.Stage.READ,"BOARD_SEARCHING");
  note=(boardReadMisses<3?"Проверяю анимацию поля · ":"Searching · калибровка сохранена · ")+reason;update();
  long generation=boardReadGeneration;
  handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused&&!captureBusy)screenshot(epoch,result);},Math.max(captureDelay(),boardReadMisses>=3?1000:0));
 }
 private void screenshot(long epoch,BoardResult result){captureImage(epoch,(pixels,t,ms)->{
  Rect r=new Rect(boardRoi),panel=panelBounds();
  if(playing2048&&GameOverScreen.detect(pixels::getPixel,armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom,panel.left,panel.top,panel.right,panel.bottom)){
   before2048=null;colorSession.cancelPending();retryBoardRead(epoch,result,"экран результата · нажмите Играть снова");return;
  }
  Board2048 board;
  try{
    Game2048AutoReader.Result detected=PipelineRead.read(metrics,()->
      Game2048AutoReader.read(pixels::getPixel,pixels.getWidth(),pixels.getHeight(),
        r.left,r.top,r.right,r.bottom,colorSession,colored2048,
        !colored2048&&selectedProfile==4&&VisualGameTarget.legacyMarket(target)
          &&before2048==null&&moves2048==0,
        before2048,direction2048,lastShotTimestamp));
    board=detected.board();
    if(detected.switched()){colored2048=true;note="2048: определена цветная палитра Маркета. Проверяю вторым кадром без ввода";update();}
   }
  catch(PipelineRead.Failure error){String detail=error.getMessage();
   retryBoardRead(epoch,result,colored2048&&detail!=null&&detail.startsWith("Неизвестная или анимированная плитка:")?detail:"ожидаю распознаваемое поле");return;}
  boardReadMisses=0;result.ready(board,t,ms);
 });}
 private boolean retryCapture(long epoch,ImageResult result,String reason){
  if(epoch!=gate.epoch()||!captureEnabled()||focusPaused||!captureRetry.allow(epoch,reason))return false;
  metrics.failure(StageMetrics.Stage.CAPTURE,reason);
  note="Снимок задержался · запрашиваю новый кадр без ввода";update();
  long generation=boardReadGeneration;
  handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&captureEnabled()&&!focusPaused&&!captureBusy)captureImage(epoch,result);},captureDelay());
  return true;
 }
 private void captureImage(long epoch,ImageResult result){
  if(epoch!=gate.epoch()||!captureEnabled())return;
  metrics.attempt(StageMetrics.Stage.CAPTURE);
  ActionGate.Ticket ticket=gate.offer(SystemClock.elapsedRealtime());if(!valid(ticket)||boardRoi==null){if(deferFocus(invalidReason(ticket)))return;failStage(StageMetrics.Stage.CAPTURE,"BINDING_OR_ROI_MISSING","Нет привязки/поля");return;}
  if(captureBusy){
   // A concurrent read request does not invalidate the session. The current
   // screenshot watchdog remains bounded and no second capture is dispatched.
   metrics.cancelled(StageMetrics.Stage.CAPTURE);
   note="Захват уже выполняется · повторный запрос пропущен";update();return;
  }
  final Rect roi=new Rect(boardRoi);
  if(!discoveringBoard&&panelOccludesCapture(roi)){
   // A user can drag the STOP panel back over the active board. Recover once
   // per armed session without making a gesture, without reading masked cells,
   // and only after the actual WindowManager layout no longer overlaps ROI.
   if(panelCoverRecoveryAttempts++==0&&!busy&&(playingGrid&&selectedProfile==9?moveBubblePanelAway(roi):movePanelAway(roi))){
    final long generation=boardReadGeneration;
    note="STOP перекрывает игровые объекты · переношу панель без ввода";update();
    afterPanelLayout(()->{
     if(epoch!=gate.epoch()||generation!=boardReadGeneration||!captureEnabled()||focusPaused)return;
     if(panelOccludesCapture(roi)){failStage(StageMetrics.Stage.CAPTURE,"PANEL_OVERLAP","Панель осталась над игровыми объектами");return;}
     postBoardTask(epoch,captureDelay(),()->{
      if(epoch==gate.epoch()&&generation==boardReadGeneration&&!captureBusy&&captureEnabled())
       captureImage(epoch,result);
     });
    });
    return;
   }
   failStage(StageMetrics.Stage.CAPTURE,playingGrid&&selectedProfile==9?"PANEL_OVERLAPS_BUBBLE_ACTIVE":"PANEL_COVERS_ROI","Панель перекрывает активное поле; безопасное перемещение не удалось");
   return;
  }
  // Current frame readers index screen-space pixels. Only full-screen windows
  // are eligible for window capture until a separate ROI transform is verified.
  final int captureWindowId=visualWindow;
  final WindowCaptureRoute.Source route;
  try{
   Point physical=new Point();wm.getDefaultDisplay().getRealSize(physical);
   route=WindowCaptureRoute.choose(Build.VERSION.SDK_INT,captureWindowId,
     armedBounds.left,armedBounds.top,armedBounds.right,armedBounds.bottom,
     physical.x,physical.y,roi.left,roi.top,roi.right,roi.bottom);
  }catch(RuntimeException invalid){
   failStage(StageMetrics.Stage.CAPTURE,"CAPTURE_SOURCE_GEOMETRY_INVALID",
     "Окно и область снимка не согласованы");return;
  }
  lastRequestedCaptureRoute=route;
  final long captureNs=SystemClock.elapsedRealtimeNanos();captureBusy=true;long request=SystemClock.elapsedRealtime();final long requestedUptime=SystemClock.uptimeMillis();final long requestId=++captureCounter;pendingCapture=requestId;captureTiming.request(requestId,request);
  TakeScreenshotCallback callback=new TakeScreenshotCallback(){
   @Override public void onSuccess(ScreenshotResult shot){captureTiming.callback(requestId,request,SystemClock.elapsedRealtime(),true,pendingCapture==requestId);android.hardware.HardwareBuffer buffer=shot.getHardwareBuffer();if(pendingCapture!=requestId){CaptureCleanup.run(buffer::close);return;}captureBusy=false;Bitmap hardware=null,bitmap=null;boolean captured=false;
    try{if(epoch!=gate.epoch()||!captureEnabled()){metrics.cancelled(StageMetrics.Stage.CAPTURE);return;}if(boardRoi==null||!roi.equals(boardRoi)){failStage(StageMetrics.Stage.CAPTURE,"ROI_CHANGED","Область снимка изменилась");return;}if(!CaptureFreshness.valid(shot.getTimestamp(),requestedUptime,SystemClock.uptimeMillis(),lastShotTimestamp)){if(!retryCapture(epoch,result,"STALE_FRAME"))failStage(StageMetrics.Stage.CAPTURE,"STALE_FRAME","Снимок устарел/повторён после повторов");return;}long previousTimestamp=lastShotTimestamp;lastShotTimestamp=shot.getTimestamp();
     // Reject unexpected native geometry before allocating the software copy.
     // HardwareBuffer is not an Image.Plane; CPU readers still require ONE ARGB copy.
     Point size=new Point();wm.getDefaultDisplay().getRealSize(size);
     if(!WindowCaptureRoute.compatibleFrame(buffer.getWidth(),buffer.getHeight(),size.x,size.y)){failStage(StageMetrics.Stage.CAPTURE,"CAPTURE_FRAME_GEOMETRY_MISMATCH","Размеры окна/дисплея не подтверждены · STOP без ввода");return;}
     hardware=Bitmap.wrapHardwareBuffer(buffer,shot.getColorSpace());if(hardware==null)throw new IllegalArgumentException("Нет пикселей");bitmap=hardware.copy(Bitmap.Config.ARGB_8888,false);
     // A near-black ROI can be a protected/muted window, transition, or a real dark scene.
     // It is UNKNOWN, never GAME_OVER, no game reward, and no input authority.
     // Sampling is bounded and allocation-free; existing capture retries stay bounded.
     if(FrameBlackoutGate.nearBlack(bitmap.getWidth(),bitmap.getHeight(),
       roi.left,roi.top,roi.right,roi.bottom,bitmap::getPixel)){
      if(retryCapture(epoch,result,"NEAR_BLACK_FRAME"))return;
      failStage(StageMetrics.Stage.CAPTURE,"NEAR_BLACK_FRAME",
        "Почти чёрный кадр: сцена не подтверждена, ввод остановлен");
      return;
     }
     final Bitmap pixels=bitmap;
     // One final window query after pixel conversion is sufficient; querying the
     // same Binder tree twice per callback can consume the entire frame budget.
     String rejection=invalidReason(ticket);
     if(rejection!=null){if(deferFocus(rejection)||retryCapture(epoch,result,rejection))return;failStage(StageMetrics.Stage.CAPTURE,rejection,"Контекст/срок снимка изменился");return;}
     if(!CaptureFreshness.valid(shot.getTimestamp(),requestedUptime,SystemClock.uptimeMillis(),previousTimestamp)){if(!retryCapture(epoch,result,"FRAME_TTL_EXPIRED"))failStage(StageMetrics.Stage.CAPTURE,"FRAME_TTL_EXPIRED","Обработка кадра превысила TTL после повторов");return;}
     // Vision V2 receives all board screenshots (2048, grid, Bubble).
     // Geometric/photometric evidence is NOT a substitute for game-specific
     // post-ACK board verification or UNKNOWN cell classification.
     Rect panelForVision=panelBounds();
     VisionV2Core.Frame evidence=observeVisionV2(pixels::getPixel,pixels.getWidth(),pixels.getHeight(),
       roi.left,roi.top,roi.right,roi.bottom,
       panelForVision.left,panelForVision.top,panelForVision.right,panelForVision.bottom,
       shot.getTimestamp(),epoch,2);
     visionV2Snapshot=evidence;
     if(evidence.status()==VisionV2Core.Status.INSUFFICIENT_PIXELS){
      if(retryCapture(epoch,result,"VISION_V2_MASKED"))return;
      failStage(StageMetrics.Stage.CAPTURE,"VISION_V2_MASKED","Недостаточно видимой области кадра");
      return;
     }
     metrics.record(StageMetrics.Stage.CAPTURE,SystemClock.elapsedRealtimeNanos()-captureNs);captured=true;captureRetry.fresh(epoch);result.ready(pixels,ticket,SystemClock.elapsedRealtime()-request);
     // A reader can synchronously STOP on an invalid scene. Never repopulate
     // a cleared preview with that revoked session's pixels after it returns.
     if(epoch!=gate.epoch()||!captureEnabled()||focusPaused||boardRoi==null||!roi.equals(boardRoi))return;
     // Board games use Accessibility screenshots rather than MediaProjection.
     // Refresh their preview too, so it cannot keep showing the last arcade.
     long previewAt=SystemClock.elapsedRealtime();
     if(diagnosticFrameAt<0||previewAt-diagnosticFrameAt>=1000){
      clearDiagnosticFrame();
      try{DiagnosticFrameSize previewSize=new DiagnosticFrameSize(roi.width(),roi.height());diagnosticFrame=Bitmap.createBitmap(previewSize.width,previewSize.height,Bitmap.Config.ARGB_8888);new Canvas(diagnosticFrame).drawBitmap(pixels,roi,new Rect(0,0,previewSize.width,previewSize.height),new Paint(Paint.FILTER_BITMAP_FLAG));diagnosticFrameAt=previewAt;diagnosticFrameGeometry="profile="+profileLabel()+" source_roi="+roi.toShortString()+" preview="+previewSize.width+"x"+previewSize.height+" frame_elapsed_ms="+previewAt;}
      catch(RuntimeException|OutOfMemoryError ignored){clearDiagnosticFrame();}
     }
    }catch(RuntimeException|OutOfMemoryError error){if(epoch==gate.epoch()){if(!captured)failStage(StageMetrics.Stage.CAPTURE,"BITMAP_FAILED","Не удалось подготовить пиксели");else stop("Ошибка обработки прочитанного кадра · захват остановлен");}}finally{Bitmap oldBitmap=bitmap,oldHardware=hardware;boolean released=CaptureCleanup.run(()->{if(oldBitmap!=null)oldBitmap.recycle();},()->{if(oldHardware!=null)oldHardware.recycle();},buffer::close);if(!released&&epoch==gate.epoch())stop("Ошибка освобождения кадра · захват остановлен");}
   }
   @Override public void onFailure(int error){captureTiming.callback(requestId,request,SystemClock.elapsedRealtime(),false,pendingCapture==requestId);if(pendingCapture!=requestId)return;captureBusy=false;if(epoch==gate.epoch()&&error==ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT&&retryCapture(epoch,result,"SCREENSHOT_INTERVAL"))return;if(epoch==gate.epoch()&&route==WindowCaptureRoute.Source.WINDOW_FULLSCREEN&&error==ERROR_TAKE_SCREENSHOT_INVALID_WINDOW){failStage(StageMetrics.Stage.CAPTURE,"SCREENSHOT_WINDOW_INVALID","Окно изменилось · перепривязка без ввода");return;}if(epoch==gate.epoch()&&error==ERROR_TAKE_SCREENSHOT_SECURE_WINDOW){failStage(StageMetrics.Stage.CAPTURE,"SCREENSHOT_SECURE_WINDOW","Защищённое окно: снимок недоступен, без обхода защиты");return;}if(epoch==gate.epoch())failStage(StageMetrics.Stage.CAPTURE,"ANDROID_SCREENSHOT_ERROR","Захват Android: ошибка "+error+". Проверьте доступ службы");}
  };
  try{WindowCaptureBridge.request(PilotService.this,route,captureWindowId,getMainExecutor(),callback);}catch(RuntimeException e){captureTiming.unavailable(requestId,request,SystemClock.elapsedRealtime());captureBusy=false;failStage(StageMetrics.Stage.CAPTURE,"SCREENSHOT_UNAVAILABLE","Захват недоступен");return;}
  final long watchdogScheduledAt=SystemClock.elapsedRealtime();captureTiming.apiReturned(requestId,request,watchdogScheduledAt);
  handler.postDelayed(()->{boolean stillPending=captureBusy&&pendingCapture==requestId&&epoch==gate.epoch();captureTiming.timeout(requestId,request,watchdogScheduledAt,SystemClock.elapsedRealtime(),4000,stillPending);if(stillPending){
   // Revoke the timed-out request ID BEFORE scheduling any retry. A late
   // callback is discarded, never interpreted as a fresh gameplay frame.
   captureBusy=false;pendingCapture=++captureCounter;
   if(!retryCapture(epoch,result,"SCREENSHOT_TIMEOUT"))
    failStage(StageMetrics.Stage.CAPTURE,"SCREENSHOT_TIMEOUT","Захват: повторный таймаут, STOP без ввода");
  }},4000);
 }
 private long captureDelay(){
  long platform=Build.VERSION.SDK_INT>=31?400:1100;
  GameScriptCatalog.Route route=gameScripts==null?null:gameScripts.route(selectedProfile);
  return route==null?platform:Math.max(platform,route.minimumFrameMs());
 }
 private void stable(long epoch,BoardResult result){
  long generation=boardReadGeneration;
  screenshot(epoch,(a,t,ms)->{
   if(generation!=boardReadGeneration||epoch!=gate.epoch())return;
   handler.postDelayed(()->{
    if(generation!=boardReadGeneration||epoch!=gate.epoch()||focusPaused)return;
    screenshot(epoch,(b,fresh,captureMs)->{
     if(generation!=boardReadGeneration||epoch!=gate.epoch())return;
     if(!a.same(b)){note="Поле меняется · ожидаю два устойчивых кадра";update();handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)stable(epoch,result);},captureDelay());return;}
     if(colored2048)try{int knownBefore=colorSession.learnedCount();colorSession.confirm(b);if(colorSession.learnedCount()>knownBefore)getSharedPreferences("color-2048",MODE_PRIVATE).edit().putString(color2048PaletteKey(),colorSession.encodeLearned()).apply();}catch(IllegalStateException error){handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)stable(epoch,result);},captureDelay());return;}
     result.ready(b,fresh,captureMs);
    });
   },captureDelay());
  });
 }
 private void start2048(){start2048(false);}
 private void start2048(boolean colored){
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid||!gate.armed()||boardRoi==null){note=colored?"Цветной 2048: привяжите игру и выберите поле 4×4":"Привязать → Поле 4×4 → Авто2048";update();return;}
  if(!RegionPickerGeometry.readable2048(new GameViewport.Box(boardRoi.left,boardRoi.top,boardRoi.right,boardRoi.bottom))){
   stop("AUTO_BOARD_GEOMETRY: 2048 требует минимум 160 пикселей и разницу сторон до 8%");return;
  }
  loadVisionTraining();
  if(!requireScriptController(GameScriptCatalog.Controller.BOARD2048))return;
  board2048Stalls.reset();
  boardReadGeneration++;boardReadMisses=0;moves2048=0;colorSession.reset();colorSession.setStrictMode(strictVision);before2048=null;colored2048=colored;
  if(colored2048||selectedProfile==4&&VisualGameTarget.legacyMarket(target)){String saved=getSharedPreferences("color-2048",MODE_PRIVATE).getString(color2048PaletteKey(),null);if(saved!=null)try{colorSession.restoreLearned(saved);}catch(IllegalArgumentException invalidPalette){note="Сохранённая цветовая палитра повреждена · начинаю с базовых плиток";}}
  long epoch=gate.epoch(),generation=boardReadGeneration;playing2048=true;compact(true);note=colored2048?"Читаю цветное поле 2048 · изучено цветов "+colorSession.learnedCount():"Читаю поле в памяти…";update();
  afterPanelLayout(()->{
   if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playing2048||focusPaused)return;
   if(!movePanelAway(boardRoi)){stop("Панель STOP закрывает поле: передвиньте её и повторите");return;}
   afterPanelLayout(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused&&!panelOutsideRoi(boardRoi)){
     stop("PANEL_COVERS_ROI: панель после перемещения закрыла 2048");return;
    }
    if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)postBoardTask(epoch,captureDelay(),()->stable(epoch,(board,t,ms)->{
   StringBuilder text=new StringBuilder("Сверьте все 16 клеток с игрой:\n");for(int i=0;i<16;i++){text.append(board.cells[i]==0?"·":board.cells[i]).append(i%4==3?"\n":"  ");}
   text.append("До STOP или конца партии. Кадры только в RAM. Это CPU-алгоритм, не обучение.");
   if(automatic()){permit.grantSession(epoch,SystemClock.elapsedRealtime());moves2048=0;mergeTotal=0;before2048=null;uiStats=text.toString();postBoardTask(epoch,captureDelay(),()->round2048(epoch));return;}
   preview=new AlertDialog.Builder(this).setTitle("2048 — начать игру?").setMessage(text.toString()).setPositiveButton("Поле верное, начать",(dialog,which)->{preview=null;if(epoch!=gate.epoch()||generation!=boardReadGeneration||!playing2048||focusPaused)return;permit.grantSession(epoch,SystemClock.elapsedRealtime());moves2048=0;mergeTotal=0;before2048=null;postBoardTask(epoch,captureDelay(),()->round2048(epoch));}).setNegativeButton("Отмена",(d,w)->stop("2048 отменён")).setCancelable(false).create();preview.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);preview.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);preview.show();
   }));});
  });
 }
 private void startColored2048(){
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid){note="Сначала остановите текущий режим";update();return;}
  if(!gate.armed())arm();
  if(!gate.armed()||boardRoi==null){note="Цветной 2048: Привязать → Выбрать поле 4×4 → Цветной 2048";update();return;}
  start2048(true);
 }
 private void round2048(long epoch){
  if(epoch!=gate.epoch()||!playing2048||focusPaused)return;
  stable(epoch,(board,ticket,captureMs)->{
   if(epoch!=gate.epoch()||!playing2048)return;
   if(before2048!=null&&!before2048.verifies(board,direction2048)){
    Board2048.Verification why=before2048.verification(board,direction2048);
    if(why==Board2048.Verification.UNCHANGED){
     GameScriptCatalog.Route route=gameScripts==null?null:gameScripts.route(selectedProfile);
     int allowed=route==null?0:route.softStalls();
     Board2048StallRecovery.Next plan=board2048Stalls.unchanged(board,epoch,SystemClock.elapsedRealtime(),allowed);
     if(plan==Board2048StallRecovery.Next.STOP){
      stop("2048: несколько ходов не дали визуального ответа · проверьте область и жесты");return;
     }
     if(plan==Board2048StallRecovery.Next.REPLAN_READ_ONLY){
      before2048=null;
      android.util.Log.i("LocalPilotStop","RECOVER 2048 no_response=quarantined ack=observed");
      note="2048: направление не ответило · исключаю его и перечитываю поле без ввода";
      update();long generation=boardReadGeneration;
      handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)round2048(epoch);},captureDelay());
      return;
     }
    }
    note="2048: Android завершил жест · "+(why==Board2048.Verification.UNCHANGED?"поле не изменилось":why==Board2048.Verification.MISSING_SPAWN?"нет ожидаемой новой плитки":"поле отличается от расчёта")+" · наблюдаю без ввода";update();long generation=boardReadGeneration;handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)round2048(epoch);},Math.max(1000,captureDelay()));return;}
   if(before2048!=null){board2048Stalls.verified();if(!saveExample("2048",before2048.cells,direction2048,board.cells))return;mergeTotal+=Verified2048.mergeReward(before2048,direction2048,board);if(!audit(SafeJournal.Event.VERIFIED_2048,0,mergeTotal)){stop("Ошибка журнала результатов");return;}before2048=null;}
   if(board.max()>=2048){stop("2048: распознана плитка 2048; сверить визуально");return;}
   if(targetIsBrowser&&!browserSceneGate.observe(SystemClock.elapsedRealtime()-Math.max(0,SystemClock.uptimeMillis()-lastShotTimestamp),true)){
    note="2048: перепроверяю сцену браузера · без ввода";update();long generation=boardReadGeneration;
    handler.postDelayed(()->{if(epoch==gate.epoch()&&generation==boardReadGeneration&&playing2048&&!focusPaused)round2048(epoch);},captureDelay());return;
   }
   metrics.attempt(StageMetrics.Stage.POLICY);long policyNs=SystemClock.elapsedRealtimeNanos();long started=SystemClock.elapsedRealtime();int d;try{d=board.chooseAvoiding(board2048Stalls.failedMask(board,epoch));}
   catch(RuntimeException error){failStage(StageMetrics.Stage.POLICY,"POLICY_FAILED","Не удалось выбрать ход");return;}metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-policyNs);long think=SystemClock.elapsedRealtime()-started;if(d<0){stop(board2048Stalls.failedMask(board,epoch)!=0?"2048: альтернативные подтверждаемые направления закончились · проверьте ROI и управление":"2048: допустимых ходов нет");return;}if(!Verified2048.mask(board)[d]){stop("2048: ход вне маски");return;}if(!valid(ticket)){if(deferFocus(invalidReason(ticket)))return;stop("План устарел");return;}
   Rect r=new Rect(boardRoi);float x=r.exactCenterX(),y=r.exactCenterY(),dx=0,dy=0;switch(d){case Board2048.LEFT:dx=-r.width()*.30f;break;case Board2048.RIGHT:dx=r.width()*.30f;break;case Board2048.UP:dy=-r.height()*.30f;break;case Board2048.DOWN:dy=r.height()*.30f;break;}
   try{board2048Stalls.sent(board,d,epoch,SystemClock.elapsedRealtime());}
   catch(IllegalArgumentException rejected){stop("2048: скрипт отклонил повтор неответившего направления");return;}
   before2048=board;direction2048=d;moves2048++;uiStats="кадр "+captureMs+" мс · CPU "+think+" мс · проверено "+(moves2048-1);note="Ход "+moves2048+" · max "+board.max()+" · кадр "+captureMs+"мс · CPU "+think+"мс";update();
   long sentBefore=dispatchedInputs;
   send(x-dx/2,y-dy/2,x+dx/2,y+dy/2,ticket,()->{board2048Stalls.ack(epoch,SystemClock.elapsedRealtime());note="Проверяю исход хода "+moves2048;update();long generation=boardReadGeneration;handler.postDelayed(()->{if(generation==boardReadGeneration)round2048(epoch);},captureDelay());});
   if(dispatchedInputs==sentBefore&&playing2048&&epoch==gate.epoch()){
    board2048Stalls.cancelledUnsent(epoch);before2048=null;moves2048--;long generation=boardReadGeneration;
    if(!focusPaused)handler.postDelayed(()->{if(generation==boardReadGeneration)round2048(epoch);},captureDelay());
   }
  });
 }

 private boolean miniMarker(AccessibilityNodeInfo root,String marker,int depth){if(root==null||depth>30)return false;if(marker.equals(String.valueOf(root.getContentDescription())))return true;for(int i=0;i<Math.min(100,root.getChildCount());i++)if(miniMarker(root.getChild(i),marker,depth+1))return true;return false;}
 private interface MiniResult {void ready(int[] board,ActionGate.Ticket ticket);}
 private void miniCapture(long epoch,MiniResult result){captureImage(epoch,(pixels,t,ms)->{Rect r=new Rect(boardRoi);int[] b;try{b=PipelineRead.read(metrics,()->MiniReader.read(miniKind,pixels::getPixel,pixels.getWidth(),pixels.getHeight(),r.left,r.top,r.right,r.bottom));}catch(PipelineRead.Failure error){stop("READ / "+error.code+": "+error.getMessage());return;}result.ready(b,t);});}
 private void miniStable(long epoch,MiniResult result){miniCapture(epoch,(a,t)->handler.postDelayed(()->miniCapture(epoch,(b,fresh)->{if(!java.util.Arrays.equals(a,b)){stop("Поле мини-игры меняется");return;}result.ready(b,fresh);}),captureDelay()));}
 private void startMini(int kind){
  if(busy||captureBusy||discoveringBoard||autoLeft>0||playing2048||playingMini||playingJumper||playingGrid||!gate.armed()||boardRoi==null){note="Привязать → выбрать поле → авторежим";update();return;}
  if(!getPackageName().equals(target)||!miniMarker(appRoot(),"LOCALPILOT_MINI_"+kind,0)){stop("Профиль поддерживает только выбранную встроенную мини-игру");return;}
  miniKind=kind;playingMini=true;compact(true);long epoch=gate.epoch();handler.postDelayed(()->miniStable(epoch,(board,ticket)->{
   StringBuilder message=new StringBuilder("Сверьте клетки: \n");int n=MiniPolicy.size(kind);for(int i=0;i<board.length;i++)message.append(board[i]).append(i%n==n-1?"\n":" ");message.append(kind==0?"0 пусто, 1 X, 2 O. До конца партии.":"0 выключено, 1 включено. До решения поля.");
   if(automatic()){permit.grantSession(epoch,SystemClock.elapsedRealtime());miniBefore=null;miniMoves=0;uiStats=message.toString();handler.postDelayed(()->miniRound(epoch),captureDelay());return;}
   preview=new AlertDialog.Builder(this).setTitle(kind==0?"Крестики-нолики":"Погаси свет").setMessage(message).setPositiveButton("Верно, разрешить",(d,w)->{preview=null;if(epoch!=gate.epoch())return;miniBefore=null;miniMoves=0;permit.grantSession(epoch,SystemClock.elapsedRealtime());handler.postDelayed(()->miniRound(epoch),captureDelay());}).setNegativeButton("Отмена",(d,w)->stop("Мини-игра отменена")).setCancelable(false).create();preview.getWindow().setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);preview.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);preview.show();
  }),captureDelay());
 }
 private void miniRound(long epoch){if(epoch!=gate.epoch()||!playingMini)return;miniStable(epoch,(board,ticket)->{
  if(miniBefore!=null&&!MiniPolicy.verifies(miniKind,miniBefore,miniAction,board)){stop("Мини-игра: исход касания не подтверждён");return;}
  if(miniBefore!=null&&!saveExample(miniKind==0?"ttt":"lights",miniBefore,miniAction,board))return;
  metrics.attempt(StageMetrics.Stage.POLICY);long policyNs=SystemClock.elapsedRealtimeNanos();int action;try{action=MiniPolicy.choose(miniKind,board);}catch(RuntimeException error){failStage(StageMetrics.Stage.POLICY,"POLICY_FAILED","Не удалось выбрать ход мини-игры");return;}metrics.record(StageMetrics.Stage.POLICY,SystemClock.elapsedRealtimeNanos()-policyNs);if(action==-1){stop("Мини-игра: терминальное поле распознано — сверить результат");return;}if(action<0){stop("Мини-игра: состояние/решение UNKNOWN");return;}
  if(!miniMarker(appRoot(),"LOCALPILOT_MINI_"+miniKind,0)){stop("Мини-игра изменилась");return;}
  int n=MiniPolicy.size(miniKind);Rect r=new Rect(boardRoi);float x=r.left+(action%n+.5f)*r.width()/n,y=r.top+(action/n+.5f)*r.height()/n;miniBefore=board.clone();miniAction=action;miniMoves++;uiStats="Проверено касаний: "+(miniMoves-1);send(x,y,x,y,ticket,()->handler.postDelayed(()->miniRound(epoch),captureDelay()));
 });}
 @Override public void onAccessibilityEvent(AccessibilityEvent e){
  // Canvas/content and our own status-label updates do not change the binding.
  // Re-querying the window tree for each such event floods the main thread and
  // can block gesture callbacks on older Android. Every dispatch and completion
  // still validates the current app, window, bounds, lock state and ticket.
  if(e==null||e.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&e.getEventType()!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return;
  if(!gate.armed())return;if(playingJumper&&jumperConsentPending)return;
  String reason=windowRejection(null,false,true);
  if(reason!=null){if(!deferFocus(reason))stop("Смена окна/блокировка — STOP ["+reason+"]");return;}
  if(focusPaused){watchFocus(gate.epoch(),++focusWatchId);return;}
  if(targetIsBrowser&&(playingJumper&&arcadeRoundSeen||playingGrid||playing2048||playingMini)
    &&e.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&target.equals(String.valueOf(e.getPackageName()))){
     // Same-package browser events may be harmless score banners or hints.
     // Quarantine new gestures until two fresh game-state reads confirm safety.
     browserSceneGate.changed(SystemClock.elapsedRealtime());
     note="Браузер изменил интерфейс · визуальная перепроверка без жестов";update();return;
    }

 }
 @Override public void onInterrupt(){CrashDiagnostics.phase("SERVICE_INTERRUPTED");stop("Служба прервана");}
 private DisplayGeometry readDisplayGeometry(){
  if(wm==null)return null;
  try{Display display=wm.getDefaultDisplay();Point size=new Point();display.getRealSize(size);
   android.util.DisplayMetrics metrics=new android.util.DisplayMetrics();display.getRealMetrics(metrics);
   return new DisplayGeometry(size.x,size.y,display.getRotation(),metrics.densityDpi);
  }catch(RuntimeException error){return null;}
 }
 @Override public void onConfigurationChanged(android.content.res.Configuration c){super.onConfigurationChanged(c);
  DisplayGeometry next=readDisplayGeometry();boolean changed=displayGeometry==null||displayGeometry.requiresRebind(next);displayGeometry=next;
  // Insets, locale or font metadata may change while the physical display and
  // target window remain the same. The normal per-frame window gate still applies.
  if(!changed){update();return;}
  stop("Поворот/конфигурация — STOP. Выберите окно игры заново");explicitWindow=false;browserProfileConfirmed=false;visualRoi=null;manualVisualRoi=false;visualOwner="";visualWindow=-1;visualWindowBounds.setEmpty();if(layout!=null){layout.x=0;layout.y=dp(48);updatePanelLayout();}}
 @Override public void onDestroy(){destroying=true;if(diagnosticUplink!=null)diagnosticUplink.close();CrashDiagnostics.phase("SERVICE_DESTROYED");permit.revoke();gate.stop();if(instance==this)instance=null;try{CaptureCleanup.run(this::hidePanel,this::clearDiagnosticFrame,this::clearRetainedGridFrame,gestureFlight::clear,()->gestureHandler.removeCallbacksAndMessages(null),()->handler.removeCallbacksAndMessages(null),()->visionWorker.shutdownNow());}finally{busy=false;super.onDestroy();}}
}
