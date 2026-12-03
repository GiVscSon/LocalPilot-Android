"""Harness v1: ONE native panel reads actual model/console state; no demo engines."""
from pathlib import Path
import unittest

ROOT=Path(__file__).resolve().parents[1]
def source(file):return (ROOT/file).read_text(encoding="utf-8")

class SingleNativeHarnessConsole(unittest.TestCase):
 def setUp(self):
  self.dash=source("app/src/main/java/org/localpilot/android/HarnessDashboardActivity.java")
  self.nes=source("game-lab/src/main/java/org/localpilot/gamelab/NesEmulatorActivity.java")
  self.model=source("model-lab/src/main/java/org/localpilot/android/ModelLabActivity.java")
  self.coordinator=source("shared/src/main/java/org/localpilot/shared/HarnessCoordinator.java")
  self.main=source("app/src/main/java/org/localpilot/android/MainActivity.java")
 def test_one_internal_activity_and_one_launcher(self):
  manifest=source("app/src/main/AndroidManifest.xml")
  self.assertIn('android:name=".HarnessDashboardActivity" android:exported="false"',manifest)
  self.assertIn('unifiedModelLabEnabled',manifest)
  self.assertIn("new Intent(this,HarnessDashboardActivity.class)",self.main)
  self.assertNotIn("android.intent.action.MAIN",self.dash)
  self.assertNotIn("dispatchGesture",self.dash)
  self.assertNotIn("WebView",self.dash)
 def test_existing_controller_is_single_owner_and_observable(self):
  self.assertIn("HarnessCoordinator.nes().snapshot()",self.dash)
  self.assertIn("public synchronized Snapshot snapshot()",self.coordinator)
  self.assertIn("HarnessCoordinator.nes()",self.nes)
  self.assertNotIn("new HarnessCoordinator()",self.dash)
  self.assertIn("HarnessCoordinator.nes().stop(",self.dash)
  self.assertIn("ConsoleAgentContract.DASHBOARD_STOP",self.dash)
  self.assertIn("ConsoleAgentContract.DASHBOARD_STOP",self.nes)
 def test_dashboard_binds_actual_model_used_on_next_nes_request(self):
  binding=source("model-lab/src/main/java/org/localpilot/android/HarnessModelBinding.java")
  self.assertIn("HarnessModelBinding.assign(this,e)",self.dash)
  self.assertIn("HarnessModelBinding.resolve(this,store.list())",self.model)
  self.assertIn("store=harnessStore(this)",self.model)
  self.assertIn("engine.proposeNesButton(",self.model)
  self.assertIn("modelSha",binding)
  self.assertIn("commit()",binding)
 def test_real_episode_journal_never_becomes_fake_reward(self):
  self.assertIn("ConsoleExperienceMemory.summary(",self.dash)
  self.assertIn("ConsoleExperienceMemory.read(",self.dash)
  self.assertIn("Награда: НЕИЗВЕСТНА",self.dash)
  self.assertIn("Награды встроенной ROM по проверенной памяти 6502:",self.dash)
  self.assertIn("ConsoleExperienceMemory.readGoals(",self.dash)
  self.assertIn("Остальные ROM: награда UNKNOWN",self.dash)
  self.assertNotIn("Универсальная награда NES",self.dash)
  self.assertIn("ConsoleExperienceMemory.readHomebrewGoals(",self.dash)
  self.assertIn("Допущено из RAM-журнала к PPO: 0",self.dash)
  self.assertIn("Общих игровых побед/счётов NES: НЕ ПОДТВЕРЖДЕНО",self.dash)
  self.assertIn("PPO/GAE: доступен в NES после 16 on-policy ходов",self.dash)
  self.assertIn("EvaluationGate: НЕ ПРОЙДЕН",self.dash)
  self.assertIn("активные веса не заменены",self.dash)
  self.assertNotIn("reward=1",self.dash)
  self.assertIn("STOP: журнал повреждён",self.dash)
 def test_nes_viewport_and_stop_are_not_pushed_offscreen_by_student_controls(self):
  self.assertIn("root.addView(actionScroll,new LinearLayout.LayoutParams(-1,",self.nes)
  self.assertIn("actionPanel.addView(studentBatchButton)",self.nes)
  self.assertIn("root.addView(stopCpuButton)",self.nes)
  self.assertNotIn("actionPanel.addView(stopCpuButton)",self.nes)
  self.assertIn("root.addView(web,new LinearLayout.LayoutParams(-1,0,1))",self.nes)
  self.assertIn("root.addView(controls)",self.nes)
 def test_gpu_is_real_backend_status_not_fake_benchmark(self):
  self.assertIn("BuildConfig.VULKAN_COMPILED",self.dash)
  self.assertIn("HarnessModelRuntime.from(this).lastGpuLayers()",self.dash)
  self.assertIn("НЕ ПОДТВЕРЖДЁН",self.dash)
  self.assertNotIn("gpuScore",self.dash)
 def test_console_sectors_and_android_navigation(self):
  for title in ("Обзор","Модели","Консоли","Эпизоды","Обучение","GPU и STOP"):
   self.assertIn('"'+title+'"',self.dash)
  script=source("tools/unified_in_app_smoke.py")
  self.assertIn('tap_text("Harness Console")',script)
  self.assertIn('wait_activity(DASH, seconds=7)',script)
  for edge in ('(NES, GAMELAB)', '(GAMELAB, MODEL)', '(MODEL, DASH)', '(DASH, MAIN)'):
   self.assertIn(edge,script)
  self.assertIn('verify_back_edge(source, destination)',script)
  self.assertIn('tap_text("Открыть ModelLab")',script)
  self.assertIn('wait_activity(NES)',script)

 def test_public_agent_start_releases_failed_request_and_ignores_stale_callback(self):
  route=self.nes.split('private void requestAiObservation(){',1)[1].split('private void requestFrozenAiObservation(){',1)[0]
  self.assertIn('if(genericVisionEpisode)stopCpuExperiment(',route)
  cb=route.split('result->{',1)[1]
  self.assertLess(cb.index('launchGeneration!=experimentGeneration'),cb.index('stopCpuExperiment('))
  self.assertIn('realGameLaunch||!aiFrozen',cb)
  stop=self.nes.split('private void stopCpuExperiment(',1)[1].split('private ',1)[0]
  self.assertIn('autoGgufRemaining=0',stop)
  self.assertIn('genericVisionEpisode=false',stop)
  self.assertIn('cancelDirectInference()',stop)

 def test_compact_game_and_agent_rejections_report_visible_feedback(self):
  self.assertIn('VOID LANCER уже загружается',self.nes)
  self.assertIn('Модель ещё не выбрана',self.nes)

 def test_gamelab_entry_is_first_in_expanded_main_and_not_duplicated(self):
  main=source("app/src/main/java/org/localpilot/android/MainActivity.java")
  primary='button(box,"Рабочее окно · игра и агент"'
  disclosure='box.addView(more);box.addView(allSections);box=allSections;'
  game='button(box,"Открыть консольную лабораторию · NES / Денди",this::openGameLab);'
  self.assertEqual(main.count(game),1)
  self.assertLess(main.index(primary),main.index(disclosure))
  self.assertLess(main.index(disclosure),main.index(game))
  self.assertLess(main.index(game),main.index('TextView help='))
  self.assertIn('startActivity(new Intent(this,org.localpilot.gamelab.RetroLibraryActivity.class))',main)

if __name__=="__main__":unittest.main()
