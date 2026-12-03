import sys
import unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
from nes_ui_roundtrip_acceptance import ROM_SHA, compare_restored, exact, nearest_rank


class NesUiEvidenceTests(unittest.TestCase):
    def test_counts_p95_as_observed_tail(self):
        self.assertEqual(nearest_rank([8,2,25,5,10],.5),8)
        self.assertEqual(nearest_rank([8,2,25,5,10],.95),25)
        for invalid in ([],[float('inf')],[-1]):
            with self.assertRaises(ValueError): nearest_rank(invalid,.95)

    def test_exact_visible_enabled_button(self):
        xml = '<hierarchy><node text="Ложный STOP" clickable="true" bounds="[8,8][19,19]"/><node text="STOP" enabled="false" clickable="true" bounds="[0,0][20,20]"/><node text="STOP" enabled="true" clickable="true" bounds="[1,2][5,8]"/></hierarchy>'
        self.assertEqual(exact(xml,'STOP',True),(3,5))
        self.assertIsNone(exact(xml,'TOP',True))

    def test_stop_must_preserve_actual_saved_machine(self):
        checkpoint=dict(romSha256=ROM_SHA,frame=70,observation={'state':1,'x':99})
        compare_restored(checkpoint,dict(checkpoint),70)
        for edit in ({'frame':71},{'observation':{'state':1,'x':100}},{'romSha256':'wrong'}):
            with self.assertRaises(ValueError): compare_restored(checkpoint,dict(checkpoint,**edit),70)
        with self.assertRaises(ValueError): compare_restored(checkpoint,checkpoint,71)
