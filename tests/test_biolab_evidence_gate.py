"""Host contract tests: synthetic fixtures test rejection, not Android acceptance."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
from run_harness_runtime_acceptance import validate_biolab

class BioLabEvidenceGate(unittest.TestCase):
    def fixture(self):
        return {"bioLabAndroid": {
            "result":"ANDROID_BIOLAB_MEMORY_PASS",
            **dict.fromkeys(("realWebView","networkBlocked","singleStep","liveTicks",
                "globalStop","nativeSaveRestore","activityRecreationRestore",
                "corruptCheckpointRejected"),True),
            **dict.fromkeys(("processDeathVerified","physicalDevice","releaseReady"),False),
            "savedTick":7,"checkpointChars":350000,
            "ecology":{"seed":"alpha","initialPopulation":293,"peakSampledPopulation":2663,
                "allThreeStagesObservedByTick":440,"batchElapsedMs":22000,
                "batchTicksPerSecond":20,"foodStressClear":True,"seedReproducible":True,
                "tabPause":True}}}

    def test_valid_contract_shape(self):
        validate_biolab(self.fixture())

    def test_missing_or_false_device_evidence(self):
        with self.assertRaises(RuntimeError):validate_biolab({})
        for field in ("realWebView","nativeSaveRestore","globalStop","corruptCheckpointRejected"):
            with self.subTest(field=field):
                e=self.fixture()
                e["bioLabAndroid"][field]=False
                with self.assertRaises(RuntimeError):validate_biolab(e)
        for field in ("physicalDevice","processDeathVerified","releaseReady"):
            with self.subTest(field=field):
                e=self.fixture()
                e["bioLabAndroid"][field]=True
                with self.assertRaises(RuntimeError):validate_biolab(e)

    def test_ecology_requires_measured_growth_and_stages(self):
        for field,value in (("allThreeStagesObservedByTick",501),("peakSampledPopulation",293),
            ("tabPause",False),("batchTicksPerSecond",float("nan")),("initialPopulation",True)):
            with self.subTest(field=field):
                e=self.fixture()
                e["bioLabAndroid"]["ecology"][field]=value
                with self.assertRaises(RuntimeError):validate_biolab(e)

class UnifiedNavigationContract(unittest.TestCase):
    def test_embedded_gamelab_is_child_not_launcher_task(self):
        root=Path(__file__).resolve().parents[1]
        source=(root/"model-lab/src/main/java/org/localpilot/android/ModelLabActivity.java").read_text()
        route=source.split('button(col,"Вернуться к консольным эмуляторам · NES"',1)[1].split('nesStatus=line',1)[0]
        self.assertIn('final boolean embedded=inUnifiedApk();',route)
        self.assertIn('Intent companion=new Intent().setClassName(',route)
        self.assertIn('if(!embedded)companion.setAction(Intent.ACTION_MAIN)',route)
        self.assertNotIn('new Intent(Intent.ACTION_MAIN)',route)
        self.assertLess(route.index('if(!embedded)'),route.index('FLAG_ACTIVITY_NEW_TASK'))
        self.assertIn('startActivity(companion);',route)
        # Existing device smoke must still exercise real Back transitions.
        smoke=(root/"tools/unified_in_app_smoke.py").read_text()
        back='adb("shell", "input", "keyevent", "KEYCODE_BACK")'
        helper=smoke.split('def verify_back_edge(',1)[1].split('def open_game_lab_from_main(',1)[0]
        self.assertEqual(helper.count(back),1)
        self.assertLess(helper.index('wait_activity(source)'),helper.index(back))
        self.assertLess(helper.index(back),helper.index('wait_activity(destination)'))
        route='((NES, GAMELAB), (GAMELAB, MODEL), (MODEL, DASH), (DASH, MAIN))'
        self.assertIn('for source, destination in '+route+':\n        verify_back_edge(source, destination)',smoke)

if __name__=="__main__":unittest.main()
