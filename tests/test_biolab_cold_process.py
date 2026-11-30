"""Host evidence-shape tests, not device acceptance."""
import sys
import unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
from run_harness_runtime_acceptance import validate_cold_pair

class ColdProcessGate(unittest.TestCase):
    def fixture(self):
        a=dict(result='COLD_READY_FOR_HOST_KILL',pid=111,savedTick=12,
               savedSha256='a'*64,nextSha256='b'*64,storedSha256='c'*64)
        b=dict(a,result='COLD_RESTORE_OBSERVED',pid=222,autoRestorePaused=True,
               physicalDevice=False,releaseReady=False)
        return a,b
    def test_exact_pair(self):
        a,b=self.fixture()
        self.assertTrue(validate_cold_pair(a,b,111,True)['processDeathVerified'])
    def test_activity_recreation_not_process_death(self):
        a,b=self.fixture()
        b['pid']=111
        with self.assertRaises(RuntimeError):validate_cold_pair(a,b,111,True)
    def test_no_observed_termination(self):
        a,b=self.fixture()
        with self.assertRaises(RuntimeError):validate_cold_pair(a,b,111,False)
    def test_corrupt_or_divergent_state(self):
        for key in ('savedSha256','nextSha256','storedSha256','savedTick','autoRestorePaused'):
            a,b=self.fixture()
            b[key]=None
            with self.subTest(key=key),self.assertRaises(RuntimeError):validate_cold_pair(a,b,111,True)

if __name__=='__main__':unittest.main()
