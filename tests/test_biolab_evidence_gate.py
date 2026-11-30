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

if __name__=="__main__":unittest.main()
