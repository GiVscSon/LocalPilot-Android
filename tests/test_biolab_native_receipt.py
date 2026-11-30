"""The binary receipt verifies real private Android file bytes, not a UI label."""
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "tools/unified_in_app_smoke.py"
spec = importlib.util.spec_from_file_location("unified_device", SOURCE)
device = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device)


def binary_receipt(tick=17, fmt="LPBIOLAB1"):
    snapshot = {
        "seed": "controlled-test", "settings": {"food": 52, "stress": 26},
        "world": {"format": fmt, "engineVersion": 1, "time": tick}
    }
    data = json.dumps(snapshot, separators=(",", ":")).encode("utf-8")
    return (b"LPBIOLAB_NATIVE1\n" + len(data).to_bytes(4, "big") +
            hashlib.sha256(data).digest() + data)


class NativeCheckpointProofTest(unittest.TestCase):
    def test_valid_exact_tick_and_sha(self):
        outcome = device.verify_native_biolab_blob(binary_receipt(), 17)
        self.assertEqual(17, outcome["savedTick"])
        self.assertEqual(64, len(outcome["nativeCheckpointSha256"]))
        self.assertGreater(outcome["nativeCheckpointBytes"], 50)

    def test_reject_tampered_bytes(self):
        data = bytearray(binary_receipt())
        data[-1] ^= 1
        with self.assertRaisesRegex(RuntimeError, "SHA256"):
            device.verify_native_biolab_blob(bytes(data), 17)

    def test_reject_false_tick(self):
        with self.assertRaisesRegex(RuntimeError, "tick/format"):
            device.verify_native_biolab_blob(binary_receipt(1), 2)

    def test_reject_wrong_magic(self):
        data = binary_receipt().replace(b"LPBIOLAB_NATIVE1\n", b"LPBIOLAB_FAKE11\n", 1)
        with self.assertRaisesRegex(RuntimeError, "magic"):
            device.verify_native_biolab_blob(data, 17)

    def test_reject_trailing_bytes(self):
        with self.assertRaisesRegex(RuntimeError, "length"):
            device.verify_native_biolab_blob(binary_receipt() + b"extra", 17)

    def test_reject_incomplete_binary(self):
        with self.assertRaisesRegex(RuntimeError, "truncated"):
            device.verify_native_biolab_blob(b"LPBIOLAB_NATIVE1\n", 17)

    def test_reject_invalid_json_even_with_valid_sha(self):
        raw = b'{"seed":'
        receipt = (b"LPBIOLAB_NATIVE1\\n" + len(raw).to_bytes(4, "big")
                   + hashlib.sha256(raw).digest() + raw)
        with self.assertRaisesRegex(RuntimeError, "invalid UTF8/JSON"):
            device.verify_native_biolab_blob(receipt, 17)

    def test_reject_non_world_data(self):
        with self.assertRaisesRegex(RuntimeError, "tick/format"):
            device.verify_native_biolab_blob(binary_receipt(fmt="OTHER"), 17)

    def test_reject_impossible_length(self):
        data = bytearray(binary_receipt())
        offset = len(b"LPBIOLAB_NATIVE1\n")
        data[offset:offset+4] = (9*1024*1024).to_bytes(4, "big")
        with self.assertRaisesRegex(RuntimeError, "length"):
            device.verify_native_biolab_blob(bytes(data), 17)


if __name__ == "__main__":
    unittest.main()
