"""Host regressions of observed PR226 ADB/scroll failures. Not Android acceptance."""
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
import xml.etree.ElementTree as ET
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
import unified_in_app_smoke as ui

SHA="85e32858daafad55b7bcd6b97a1343ee0661188e8036f9862d14d6b563142f50"
TITLE="Импорт GGUF"

def dialog(text="", package=ui.PACKAGE):
    r=ET.Element("hierarchy")
    ET.SubElement(r,"node",{"package":package,"text":TITLE})
    ET.SubElement(r,"node",{"package":package,"text":text,"class":"android.widget.EditText","enabled":"true","bounds":"[70,557][1010,675]"})
    return ET.tostring(r,encoding="unicode")

class VerifiedEntry(unittest.TestCase):
    def test_recovers_dropped_suffix_from_fresh_prefix(self):
        value=""; writes=[]
        def device(*args):
            nonlocal value
            if args[:3]==("shell","input","text"):
                writes.append(args[3]);value+=args[3][:-2] if len(writes)==1 else args[3]
        with patch.object(ui,"dump_ui",side_effect=lambda:dialog(value)),patch.object(ui,"adb",side_effect=device):
            ui.enter_verified_sha256(SHA,TITLE)
        self.assertEqual(value,SHA)
        self.assertGreater(len(writes),8)
        self.assertTrue(all(len(x)<=8 for x in writes))

    def test_wrong_character_fails_without_picker(self):
        with patch.object(ui,"dump_ui",side_effect=[dialog(),dialog("f")]),patch.object(ui,"adb") as adb:
            with self.assertRaisesRegex(RuntimeError,"mismatch"):
                ui.enter_verified_sha256(SHA,TITLE)
        self.assertEqual(adb.call_count,2)

    def test_no_progress_fails_closed(self):
        with patch.object(ui,"dump_ui",return_value=dialog()),patch.object(ui,"adb") as adb:
            with self.assertRaisesRegex(RuntimeError,"no progress"):
                ui.enter_verified_sha256(SHA,TITLE)
        self.assertEqual(adb.call_count,3)

    def test_wrong_window_or_preexisting_input_refused(self):
        for xml in (dialog(package="foreign.pkg"),dialog("85e")):
            with patch.object(ui,"dump_ui",return_value=xml),patch.object(ui,"adb") as adb:
                with self.assertRaises(RuntimeError):ui.enter_verified_sha256(SHA,TITLE)
                adb.assert_not_called()

    def test_hint_is_not_a_digest(self):
        self.assertEqual(ui.checksum_input(dialog("Ожидаемый SHA-256 (необязательно)"),TITLE)[0],"")

    def test_bad_pin_refused_before_ui(self):
        with patch.object(ui,"dump_ui") as dump:
            with self.assertRaises(ValueError):ui.enter_verified_sha256("a"*53,TITLE)
            dump.assert_not_called()

    def test_scroll_stays_inside_observed_phone_viewport(self):
        xml=f'<hierarchy><node package="{ui.PACKAGE}" scrollable="true" enabled="true" bounds="[31,820][1049,1779]"/></hierarchy>'
        with patch.object(ui,"adb") as adb:
            self.assertTrue(ui.scroll_up(xml));args=adb.call_args.args
            self.assertEqual(args[:3],("shell","input","swipe"))
            self.assertTrue(820<int(args[4])<1779 and 820<int(args[6])<1779)
        with patch.object(ui,"adb") as adb:
            self.assertFalse(ui.scroll_up('<hierarchy/>'));adb.assert_not_called()

if __name__=="__main__":unittest.main()
