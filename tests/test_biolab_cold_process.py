"""Host evidence-shape tests, not device acceptance."""
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
from run_harness_runtime_acceptance import install_biolab_upgrade, validate_cold_pair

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

class UpgradeGate(unittest.TestCase):
    @patch('run_harness_runtime_acceptance.command')
    def test_requires_in_place_install_of_higher_version(self, adb):
        adb.side_effect=['  versionCode=58 minSdk=30','Success','  versionCode=59 minSdk=30']
        self.assertEqual(install_biolab_upgrade(Path('upgrade.apk')),
                         {'oldVersionCode':58,'newVersionCode':59})
        adb.assert_any_call('adb','install','-r','upgrade.apk',timeout=90)

    @patch('run_harness_runtime_acceptance.command')
    def test_reinstall_does_not_count_as_upgrade(self, adb):
        adb.side_effect=['  versionCode=58','Success','  versionCode=58']
        with self.assertRaisesRegex(RuntimeError,'strictly higher'):
            install_biolab_upgrade(Path('upgrade.apk'))

if __name__=='__main__':unittest.main()
