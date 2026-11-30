"""Gradle CI must never turn a compilation error into an accepted build."""
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "tools/retry_gradle_registry.py"
spec = importlib.util.spec_from_file_location("retry_gradle", SOURCE)
retry = importlib.util.module_from_spec(spec)
spec.loader.exec_module(retry)


class RetryContractTests(unittest.TestCase):
    def test_recognizes_real_maven_429(self):
        self.assertTrue(retry.should_retry(
            "Could not GET https://repo.maven.apache.org/path\n"
            "Received status code 429 from server: Too Many Requests"))

    def test_recognizes_transient_plugin_portal_503(self):
        self.assertTrue(retry.should_retry(
            "HTTP 503 from plugins.gradle.org cache\n"))

    def test_rejects_compilation_error_even_when_word_http_present(self):
        self.assertFalse(retry.should_retry(
            "Execution failed in src/HTTP.java\n> java.lang.CompileException"))

    def test_rejects_random_429_unrelated_to_registry(self):
        self.assertFalse(retry.should_retry("Game returned HTTP 429"))

    def test_no_retries_for_compile_errors(self):
        with tempfile.TemporaryDirectory() as d:
            marker = Path(d) / "count"
            code = ("from pathlib import Path\nimport sys\n"
                    f"m=Path({str(marker)!r})\n"
                    "i=int(m.read_text()) if m.exists() else 0\n"
                    "m.write_text(str(i+1))\n"
                    "print('error: cannot find symbol')\nsys.exit(4)\n")
            self.assertEqual(4, retry.run([sys.executable, "-c", code], [0, 0]))
            self.assertEqual("1", marker.read_text())

    def test_recovers_only_after_actual_successful_retry(self):
        with tempfile.TemporaryDirectory() as d:
            marker = Path(d) / "count"
            code = ("from pathlib import Path\nimport sys\n"
                    f"m=Path({str(marker)!r})\n"
                    "i=int(m.read_text()) if m.exists() else 0\n"
                    "m.write_text(str(i+1))\n"
                    "if i<2:\n"
                    " print('Could not GET https://repo.maven.apache.org/maven2/test')\n"
                    " print('Received status code 429 from server')\n"
                    " sys.exit(1)\n"
                    "print('BUILD SUCCESSFUL')\n")
            self.assertEqual(0, retry.run([sys.executable, "-c", code], [0, 0]))
            self.assertEqual("3", marker.read_text())

    def test_persistent_429_fails_after_bounded_attempts(self):
        with tempfile.TemporaryDirectory() as d:
            marker = Path(d) / "count"
            code = ("from pathlib import Path\nimport sys\n"
                    f"m=Path({str(marker)!r})\n"
                    "i=int(m.read_text()) if m.exists() else 0\n"
                    "m.write_text(str(i+1))\n"
                    "print('https://repo.maven.apache.org/maven2/test')\n"
                    "print('Received status code 429 from server')\nsys.exit(1)\n")
            self.assertEqual(1, retry.run([sys.executable, "-c", code], [0, 0]))
            self.assertEqual("3", marker.read_text())

    def test_missing_executable_not_accepted(self):
        self.assertEqual(127, retry.run(["/missing-localpilot-gradle-executable"], [0]))

    def test_empty_command_fails(self):
        with self.assertRaisesRegex(ValueError, "Expected executable"):
            retry.run([], [0])


if __name__ == "__main__":
    unittest.main()
