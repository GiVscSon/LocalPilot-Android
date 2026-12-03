import sys
import unittest
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
import nes_fast_motor_device_acceptance as step


class FastStepEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.entry=dict(epoch="1",frame=110,frameHash="789",x=120)
        self.raw=("epoch=1 button=RIGHT+A before=110 beforeHash=789 after=126 afterHash=401 "
                  "x0=120 x1=152 shots0=0 shots1=3 bullets0=0 bullets1=3")

    def test_receipt_requires_same_saved_frame_and_real_effects(self):
        self.assertEqual(step.verify_receipt(self.raw,self.entry)["xAfter"],152)
        for old,new in (("after=126","after=125"),("afterHash=401","afterHash=789"),
                        ("before=110","before=109"),("x1=152","x1=120"),
                        ("shots1=3 bullets0=0 bullets1=3","shots1=0 bullets0=0 bullets1=0"),
                        ("epoch=1","epoch=2"),("RIGHT+A","A")):
            with self.subTest(old=old),self.assertRaises(ValueError):
                step.verify_receipt(self.raw.replace(old,new),self.entry)

    def test_saved_ram_must_confirm_the_receipt_after_stop(self):
        row=step.verify_receipt(self.raw,self.entry)
        saved=dict(romSha256=step.ROM_SHA,frame=126,hash=401,observation=dict(state=1,x=152,shots=3))
        step.verify_post_stop(saved,row)
        for override in (dict(frame=127),dict(hash=0),
                         dict(observation=dict(state=1,x=152,shots=0))):
            with self.assertRaises(ValueError):
                step.verify_post_stop(dict(saved,**override),row)
