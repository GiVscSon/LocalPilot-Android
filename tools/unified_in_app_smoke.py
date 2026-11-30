#!/usr/bin/env python3
"""UI acceptance for the ONE LocalPilot test APK.

Runs only on an isolated Android emulator, never on a physical phone.
Does not enable Accessibility, use model weights, claim model output correctness,
perform game gestures or certify a stable release. Reads only the newly
created fixed-path app-private BioLab test checkpoint on an isolated emulator.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "org.localpilot.android.dev.unified"
MAIN = "org.localpilot.android.MainActivity"
MODEL = "org.localpilot.android.ModelLabActivity"
DASH = "org.localpilot.android.HarnessDashboardActivity"
GAMELAB = "org.localpilot.gamelab.RetroLibraryActivity"
NES = "org.localpilot.gamelab.NesEmulatorActivity"
UI_PATH = "/data/local/tmp/localpilot-unified-smoke.xml"
BOUNDS = re.compile(r"^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$")
HARNESS_NAVIGATION: list[dict] = []
LAST_HARNESS_UI = ""


def adb(*argv: str, timeout: int = 45) -> str:
    command = ["adb", *argv]
    result = subprocess.run(command, capture_output=True, text=True,
                            timeout=timeout, check=False)
    if result.returncode != 0:
        # This is an isolated CI emulator. Preserve bounded actual ADB errors:
        # the former exception type alone hid whether UiAutomator or the app failed.
        detail = (result.stderr.strip() or result.stdout.strip())[-800:]
        raise RuntimeError("ADB failed: " + " ".join(argv[:4]) +
                           " (exit=" + str(result.returncode) + ") " + detail)
    return result.stdout


def is_emulator() -> bool:
    return (adb("shell", "getprop", "ro.kernel.qemu").strip() == "1" or
            adb("shell", "getprop", "ro.boot.qemu").strip() == "1")


def screen_size() -> tuple[int, int]:
    match = re.search(r"Physical size:\s*(\d+)x(\d+)",
                      adb("shell", "wm", "size"))
    if not match:
        raise RuntimeError("Unable to determine emulator display size")
    width, height = int(match.group(1)), int(match.group(2))
    if width < 320 or height < 480:
        raise RuntimeError("Unexpected Android display size")
    return width, height


def target_bounds(xml_text: str, label: str) -> tuple[int, int] | None:
    """Locate a visible UI node using a bounded text substring, no OCR."""
    root = ET.fromstring(xml_text)
    candidates = []
    for node in root.iter("node"):
        label_text = node.attrib.get("text", "")
        description = node.attrib.get("content-desc", "")
        visible = label_text + " " + description
        if label.casefold() not in visible.casefold():
            continue
        box = BOUNDS.fullmatch(node.attrib.get("bounds", ""))
        if box is None:
            continue
        x1, y1, x2, y2 = (int(n) for n in box.groups())
        if x1 < x2 and y1 < y2:
            # A parent/label may contain the same text as a real Button.
            # Prefer the actual clickable node and exact accessible text.
            rank = (2 if node.attrib.get("clickable") == "true" else 0) + (
                1 if label.casefold() == label_text.strip().casefold() or
                     label.casefold() == description.strip().casefold() else 0)
            candidates.append((rank,(x1+x2)//2,(y1+y2)//2))
    if not candidates:
        return None
    candidates.sort(reverse=True)
    return candidates[0][1], candidates[0][2]


def recover_system_ui_anr(xml_text: str) -> bool:
    """Acknowledge only Android SYSTEM UI's transient Wait dialog.

    Never dismiss an ANR of LocalPilot or any other application, and never
    return a passing activity result merely because the dialog disappeared.
    """
    root = ET.fromstring(xml_text)
    texts = [node.attrib.get("text", "").strip().casefold()
             for node in root.iter("node")]
    if not any(label in ("system ui isn't responding",
                         "system ui is not responding") for label in texts):
        return False
    wait = None
    for node in root.iter("node"):
        if node.attrib.get("text", "").strip().casefold() != "wait":
            continue
        box = BOUNDS.fullmatch(node.attrib.get("bounds", ""))
        if box is None:
            continue
        x1, y1, x2, y2 = (int(n) for n in box.groups())
        if x1 < x2 and y1 < y2:
            wait = ((x1 + x2) // 2, (y1 + y2) // 2)
            break
    if wait is None:
        raise RuntimeError("System UI ANR detected; no safe Wait action")
    adb("shell", "input", "tap", str(wait[0]), str(wait[1]), timeout=15)
    return True


def dump_ui() -> str:
    """Require a FRESH, real UiAutomator hierarchy; never accept cached XML."""
    failures = []
    for compressed in (False, True, False, True, False):
        try:
            # Removing only our own scratch dump prevents a stale false PASS.
            adb("shell", "rm", "-f", UI_PATH, timeout=12)
            command = ("shell", "uiautomator", "dump")
            if compressed:
                command += ("--compressed",)
            adb(*command, UI_PATH, timeout=45)
            value = adb("shell", "cat", UI_PATH, timeout=15)
            root = ET.fromstring(value)
            if root.tag != "hierarchy" or not list(root.iter("node")):
                raise RuntimeError("UiAutomator returned no accessible UI nodes")
            if recover_system_ui_anr(value):
                failures.append("System UI ANR dialog: selected Wait, must reverify app")
                time.sleep(2)
                continue
            return value
        except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired) as error:
            failures.append(type(error).__name__ + ": " + str(error)[-550:])
            time.sleep(2)
    raise RuntimeError("Unable to read on-device UI hierarchy; attempts: " +
                       " | ".join(failures)[-1700:])


def write_failure_diagnostics(output: Path, error: Exception) -> None:
    """Capture bounded emulator evidence without modifying system settings."""
    if not is_emulator():
        return # This CI helper never captures a user's physical-device UI.
    directory = output.parent
    directory.mkdir(parents=True, exist_ok=True)
    evidence = {"result": "FAIL", "exception": str(error)[:1800],
                "source": "isolated Android CI emulator", "releaseReady": False}
    evidence["harness_navigation"] = HARNESS_NAVIGATION[-8:]
    try:
        xml = dump_ui()
        (directory / "failure-ui.xml").write_text(xml, encoding="utf-8")
        labels = [n.get("text") or n.get("content-desc") for n in ET.fromstring(xml).iter("node")]
        evidence["fresh_failure_ui_text"] = " | ".join(x for x in labels if x)[:6000]
        print("ISOLATED_EMULATOR_FAILURE_UI " + evidence["fresh_failure_ui_text"], flush=True)
    except (RuntimeError, OSError, ET.ParseError, subprocess.TimeoutExpired) as diagnostic:
        evidence["fresh_failure_ui_error"] = str(diagnostic)[-500:]
    if LAST_HARNESS_UI:
        (directory / "last-harness-ui.xml").write_text(LAST_HARNESS_UI, encoding="utf-8")
    for name, args in (
        ("focus", ("shell", "dumpsys", "window")),
        ("activity", ("shell", "dumpsys", "activity", "activities")),
        ("crashes", ("shell", "logcat", "-d", "-t", "250", "-s",
                     "AndroidRuntime:E", "UiAutomator:E", "ActivityTaskManager:E", "LocalPilotBioLab:E")),
    ):
        try:
            value = adb(*args, timeout=20)
            evidence[name] = value[-3500:]
        except (RuntimeError, subprocess.TimeoutExpired, OSError) as diagnostic:
            evidence[name + "_error"] = str(diagnostic)[-350:]
    (directory / "failure-diagnostics.json").write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    # Screenshots come only from the ephemeral test emulator, not a user phone.
    try:
        image = subprocess.run(["adb", "exec-out", "screencap", "-p"],
                               capture_output=True, timeout=20, check=False)
        if image.returncode == 0 and image.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
            (directory / "failure-screen.png").write_bytes(image.stdout)
    except (OSError, subprocess.TimeoutExpired):
        pass


def scroll_up() -> None:
    width, height = screen_size()
    x = width // 2
    adb("shell", "input", "swipe", str(x), str(int(height * .78)),
        str(x), str(int(height * .26)), "280")


def expand_compact_details(xml_text=None) -> bool:
    """Open the visible disclosure in our app; never bypass or hide UI changes in tests."""
    xml_text = dump_ui() if xml_text is None else xml_text
    point = target_bounds(xml_text, "Открыть дополнительные настройки")
    if point is None:
        return False
    current = resumed_activity()
    if not any(PACKAGE + "/" + activity in current for activity in (MAIN, NES)):
        raise RuntimeError("Compact disclosure is not in the expected LocalPilot activity")
    adb("shell", "input", "tap", str(point[0]), str(point[1]))
    return True


def tap_text(label: str, swipes: int = 6) -> None:
    global LAST_HARNESS_UI
    for index in range(swipes + 1):
        xml = dump_ui()
        bounds = target_bounds(xml, label)
        if bounds is not None:
            # UiAutomator can sample a moving ScrollView during fling/layout.
            # Require a second fresh hierarchy with the same target coordinates
            # before injecting a tap; never substitute a direct activity launch.
            time.sleep(.35)
            confirmed = dump_ui()
            if target_bounds(confirmed, label) != bounds:
                continue
            xml = confirmed
            if label == "Harness Console":
                LAST_HARNESS_UI = xml if len(xml) <= 131072 else ""
                HARNESS_NAVIGATION.append({"event": "fresh_harness_tap", "point": list(bounds),
                    "ui_sha256": hashlib.sha256(xml.encode("utf-8")).hexdigest()})
                del HARNESS_NAVIGATION[:-8]
            adb("shell", "input", "tap", str(bounds[0]), str(bounds[1]))
            return
        if index < swipes:
            if expand_compact_details(xml):
                continue
            scroll_up()
            time.sleep(.35)
    raise RuntimeError("Required in-app button not visible: " + label)


def tap_harness_and_verify() -> int:
    """Test the real dashboard intent, not a neighboring ModelLab tap.

    One bounded retry is permitted only on the verified MAIN or MODEL route.
    Every retry has to re-dump the fresh clickable node and actually open DASH.
    No fallback to explicit am start of an unexported activity, and no false PASS.
    """
    for attempt in range(2):
        tap_text("Harness Console")
        try:
            wait_activity(DASH, seconds=7)
            return attempt
        except RuntimeError as error:
            if attempt == 1:
                raise RuntimeError("Harness button did not open native dashboard after "
                                   "two fresh UI taps: " + str(error))
            current = resumed_activity()
            HARNESS_NAVIGATION.append({"event": "dashboard_not_resumed", "activity": current[:500]})
            del HARNESS_NAVIGATION[:-8]
            if PACKAGE + "/" + MAIN in current:
                # Observed cold-launch no-op: Main is still resumed. Re-read the
                # actual visible button once; no game action has been requested.
                visible = dump_ui()
                text = " ".join(n.attrib.get("text", "").casefold()
                                for n in ET.fromstring(visible).iter("node"))
                if "isn't responding" in text or "is not responding" in text:
                    raise RuntimeError("App ANR during Harness navigation; no retry")
                if target_bounds(visible, "Harness Console") is None:
                    raise RuntimeError("Main resumed without visible Harness button; no retry")
                wait_activity(MAIN)
                continue
            if PACKAGE + "/" + MODEL not in current:
                raise RuntimeError("Unexpected app route after Harness click: " + current)
            # Only recover an actual neighboring ModelLab navigation;
            # never dismiss an ANR or conceal an unrecognized activity.
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            wait_activity(MAIN)
            time.sleep(.8)
    raise RuntimeError("Harness UI launch unverified")


def resumed_activity() -> str:
    text = adb("shell", "dumpsys", "activity", "activities", timeout=15)
    lines = [line.strip() for line in text.splitlines()
             if ("topResumedActivity" in line or
                 "mResumedActivity" in line or
                 "ResumedActivity:" in line)]
    matches = [line for line in lines if PACKAGE + "/" in line]
    if not matches:
        raise RuntimeError("No resumed activity in the installed LocalPilot test package")
    return matches[-1]


def wait_activity(class_name: str, seconds: int = 12) -> None:
    deadline = time.monotonic() + seconds
    last = ""
    while time.monotonic() < deadline:
        try:
            last = resumed_activity()
        except RuntimeError:
            pass
        if PACKAGE + "/" + class_name in last:
            return
        time.sleep(.4)
    raise RuntimeError("Activity did not resume: " + class_name +
                       "; last=" + last[:200])


def one_process() -> str:
    pids = adb("shell", "pidof", PACKAGE).strip().split()
    if len(pids) != 1 or not pids[0].isdigit():
        raise RuntimeError("Unified APK is not running as one Android process")
    return pids[0]


def companion_absent(package: str) -> bool:
    # Android may return exit code 1 with no output for 'pm path <absent>'.
    # 'pm list packages <filter>' succeeds on absence. Require exact match,
    # never treat a failed ADB invocation as proof of non-installation.
    listing = adb("shell", "pm", "list", "packages", package)
    return all(line.strip() != "package:" + package
               for line in listing.splitlines())


def verify_nes_model_library(process: str) -> dict:
    """Use visible controls and the real SAF picker; never inject an import URI."""
    tap_text("Управление моделями NES", swipes=0)
    tap_text("Статус выбранной модели", swipes=0)
    tap_text("Закрыть", swipes=0)
    tap_text("Управление моделями NES", swipes=0)
    tap_text("Импорт GGUF", swipes=0)
    tap_text("Выбрать файл", swipes=0)
    picker = dump_ui()
    packages = {n.get("package", "") for n in ET.fromstring(picker).iter("node")}
    if not any("documentsui" in package for package in packages):
        raise RuntimeError("System SAF document picker did not open")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_activity(NES)
    xml = dump_ui()
    for label in ("STOP", "Управление моделями NES", "Импорт модели отменён"):
        if target_bounds(xml, label) is None:
            raise RuntimeError("SAF cancel did not return intact NES workspace: " + label)
    tap_text("STOP", swipes=0)
    if one_process() != process:
        raise RuntimeError("Model library replaced NES process")
    return {"name": "nes_model_library_and_saf_cancel", "status": "PASS",
            "actualModelImport": "NOT_TESTED", "modelInference": "NOT_TESTED"}


def microcosm_tick(xml: str) -> int | None:
    for node in ET.fromstring(xml).iter("node"):
        for attr in ("text", "content-desc"):
            match = re.fullmatch(r"Такт\s+([0-9][0-9\s]*)", node.get(attr, ""))
            if match:
                return int("".join(match[1].split()))
    return None


def wait_microcosm_ready() -> None:
    # A static "Такт 0" in the HTML is not evidence of a live world.
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        xml = dump_ui()
        if target_bounds(xml, "Движок готов") is not None:
            return
        if target_bounds(xml, "вычислительное ядро Микрокосма не инициализировалось") is not None:
            raise RuntimeError("Microcosm WebView initialization failed")
        time.sleep(.4)
    raise RuntimeError("Microcosm engine did not report readiness")


def wait_microcosm_tick(expected: int | None = None) -> int:
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        tick = microcosm_tick(dump_ui())
        if tick is not None and (expected is None or tick == expected):
            return tick
        time.sleep(.4)
    raise RuntimeError("Microcosm did not expose the expected world tick: " + str(expected))


def verify_native_biolab_blob(blob: bytes, expected_tick: int) -> dict:
    """Verify an actual LPBIOLAB_NATIVE1 envelope; no raw world bytes in JSON."""
    magic = b"LPBIOLAB_NATIVE1\n"
    minimum = len(magic) + 4 + 32
    if len(blob) < minimum or blob[:len(magic)] != magic:
        raise RuntimeError("Native BioLab checkpoint magic absent or truncated")
    size = int.from_bytes(blob[len(magic):len(magic)+4], "big")
    if not 0 < size <= 8 * 1024 * 1024 or len(blob) != minimum + size:
        raise RuntimeError("Native BioLab checkpoint length mismatch")
    expected_sha = blob[len(magic)+4:minimum]
    payload = blob[minimum:]
    if hashlib.sha256(payload).digest() != expected_sha:
        raise RuntimeError("Native BioLab checkpoint SHA256 mismatch")
    try:
        data = json.loads(payload.decode("utf-8"))
    except (ValueError, UnicodeError) as error:
        raise RuntimeError("Native BioLab checkpoint invalid UTF8/JSON") from error
    if not isinstance(data, dict):
        raise RuntimeError("Native BioLab checkpoint not an object")
    world = data.get("world")
    if (not isinstance(data.get("seed"), str)
        or not data["seed"].strip()
        or len(data["seed"]) > 64
        or not isinstance(data.get("settings"), dict)
        or not isinstance(world, dict)
        or world.get("format") != "LPBIOLAB1"
        or type(world.get("engineVersion")) is not int
        or world["engineVersion"] != 1
        or type(world.get("time")) is not int
        or world["time"] != expected_tick):
        raise RuntimeError("Native BioLab world tick/format mismatch")
    return {"nativeCheckpointSha256": expected_sha.hex(),
            "nativeCheckpointBytes": len(blob), "engineVersion": 1,
            "savedTick": expected_tick}


def read_biolab_native_receipt(expected_tick: int) -> dict:
    """Read only our emulator test package's known private world path."""
    path = "files/biolab-checkpoints/current.lpbiolab"
    command = ["adb", "exec-out", "run-as", PACKAGE, "cat", path]
    for attempt in range(3):
        try:
            completed = subprocess.run(command, capture_output=True,
                                       timeout=20, check=False)
        except subprocess.TimeoutExpired:
            if attempt < 2:
                time.sleep(1)
                continue
            raise RuntimeError("BioLab private checkpoint ADB timeout")
        if completed.returncode == 0:
            if not 0 < len(completed.stdout) <= 8*1024*1024+100:
                raise RuntimeError("BioLab checkpoint missing or too large")
            return verify_native_biolab_blob(completed.stdout, expected_tick)
        note = completed.stderr.decode("utf-8", "replace")[-180:].lower()
        if attempt < 2 and any(x in note for x in
                               ("offline", "closed", "transport", "device not found")):
            time.sleep(1)
            continue
        raise RuntimeError("BioLab checkpoint not verified on device: ADB exit=" +
                           str(completed.returncode) + " error=" + note[:120])
    raise RuntimeError("BioLab checkpoint not verified")


def verify_microcosm_persistence(process: str) -> tuple[dict, str]:
    """Use the shipped WebView controls, then force-stop only the emulator test app."""
    tap_text("Микрокосм", swipes=0)
    wait_microcosm_ready()
    initial_tick = wait_microcosm_tick()
    tap_text("Один такт симуляции")
    saved_tick = wait_microcosm_tick(initial_tick + 1)
    tap_text("Сохранить мир")
    if target_bounds(dump_ui(), "Мир сохранён") is None:
        scroll_up()
        if target_bounds(dump_ui(), "Мир сохранён") is None:
            raise RuntimeError("Microcosm did not report a successful save")

    native_proof = read_biolab_native_receipt(saved_tick)

    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/" + MAIN)
    wait_activity(MAIN)
    restarted_process = one_process()
    if restarted_process == process:
        raise RuntimeError("Microcosm restart did not replace the process")
    tap_harness_and_verify()
    tap_text("Микрокосм", swipes=0)
    wait_microcosm_ready()
    wait_microcosm_tick(saved_tick)
    if read_biolab_native_receipt(saved_tick) != native_proof:
        raise RuntimeError("BioLab native checkpoint changed during app restart")
    if target_bounds(dump_ui(), "Продолжить") is None:
        scroll_up()
        if target_bounds(dump_ui(), "Продолжить") is None:
            raise RuntimeError("Microcosm did not show the paused control after restore")
    return ({"name": "microcosm_world_restores_after_process_restart", "status": "PASS",
             "savedTick": saved_tick, "restoredPaused": True,
             "nativeAtomicCheckpoint": native_proof}, restarted_process)


def verify(apk: Path, output: Path) -> dict:
    if not is_emulator():
        raise RuntimeError("EMULATOR_ONLY: will not install/test on a physical phone")
    if not apk.is_file():
        raise RuntimeError("Missing single unified APK; do not substitute three test APKs")
    if not companion_absent("org.localpilot.modellab"):
        raise RuntimeError("Separate ModelLab APK exists: test requires only one installation")
    if not companion_absent("org.localpilot.gamelab"):
        raise RuntimeError("Separate GameLab APK exists: test requires only one installation")
    accessibility_before = adb("shell", "settings", "get", "secure",
                               "enabled_accessibility_services").strip()
    adb("install", str(apk), timeout=100)
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/" + MAIN)
    wait_activity(MAIN)
    process = one_process()
    checks = [{"name": "single_installed_application", "status": "PASS"}]

    harness_navigation_retries = tap_harness_and_verify()
    if one_process() != process:
        raise RuntimeError("Harness panel started a second Android process")
    if target_bounds(dump_ui(), "LocalPilot · Harness Console") is None:
        raise RuntimeError("Native unified Harness console did not render")
    checks.append({"name": "native_harness_console_screen", "status": "PASS",
                   "boundedNavigationRetries": harness_navigation_retries})
    microcosm, process = verify_microcosm_persistence(process)
    checks.append(microcosm)

    tap_text("Окружения", swipes=0)
    workspace = dump_ui()
    if target_bounds(workspace, "Активная работа:") is None:
        raise RuntimeError("Harness environment state did not render")
    stop_reason = "Последний STOP NES: DASHBOARD_USER_STOP"
    if target_bounds(workspace, stop_reason) is not None:
        raise RuntimeError("Expected a fresh coordinator before tapping global STOP")
    tap_text("■ STOP · NES + Android", swipes=0)
    if target_bounds(dump_ui(), stop_reason) is None:
        raise RuntimeError("Global STOP did not reach the idle NES coordinator")
    checks.append({"name": "workspace_visible_stop_reaches_idle_nes", "status": "PASS"})
    tap_text("Обзор", swipes=0)
    # A tab switch may retain the prior scroll offset on a compact phone.
    # Search both directions through visible UI, never launch ModelLab directly.
    for _ in range(6):
        if target_bounds(dump_ui(), "Открыть ModelLab") is not None:
            break
        width, height = screen_size()
        adb("shell", "input", "swipe", str(width // 2), str(int(height * .28)),
            str(width // 2), str(int(height * .78)), "280")
        time.sleep(.35)

    tap_text("Открыть ModelLab")
    wait_activity(MODEL)
    if one_process() != process:
        raise RuntimeError("ModelLab launched in a different process")
    if target_bounds(dump_ui(), "ModelLab · локальные нейросети") is None:
        raise RuntimeError("Embedded ModelLab screen title not visible")
    checks.append({"name": "in_app_model_lab_screen", "status": "PASS"})

    tap_text("Вернуться к консольным эмуляторам")
    wait_activity(GAMELAB)
    if one_process() != process:
        raise RuntimeError("GameLab launched in a different process")
    checks.append({"name": "in_app_game_lab_navigation", "status": "PASS"})

    tap_text("Играть в NES / Денди")
    wait_activity(NES)
    if one_process() != process:
        raise RuntimeError("NES launched in a different process")
    checks.append({"name": "in_app_nes_navigation", "status": "PASS"})

    compact_xml = dump_ui()
    for label in ("Модель агента NES", "Запустить выбранного агента NES", "Учить Student", "STOP"):
        if target_bounds(compact_xml, label) is None:
            raise RuntimeError("Compact workspace control missing: " + label)
    if target_bounds(compact_xml, "Запустить тестовую NES-игру") is not None:
        raise RuntimeError("Advanced controls must initially be collapsed")
    root = ET.fromstring(compact_xml)
    viewport = next((BOUNDS.fullmatch(n.get("bounds", "")) for n in root.iter("node")
                     if n.get("class") == "android.webkit.WebView"), None)
    if viewport is None or int(viewport[4])-int(viewport[2]) < screen_size()[1]*.35:
        raise RuntimeError("Compact NES viewport is too small")
    image = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=True, timeout=20).stdout
    if not image.startswith(b"\x89PNG\r\n\x1a\n") or len(image)>4*1024*1024:
        raise RuntimeError("Compact workspace screenshot invalid")
    output.parent.mkdir(parents=True,exist_ok=True)
    (output.parent/"compact-workspace.png").write_bytes(image)
    if not expand_compact_details(compact_xml):
        raise RuntimeError("Advanced disclosure unavailable")
    expanded = dump_ui()
    if target_bounds(expanded, "STOP") is None or target_bounds(expanded,"Скрыть дополнительные настройки") is None:
        raise RuntimeError("Expanded details hid STOP or cannot be collapsed")
    tap_text("Скрыть дополнительные настройки",swipes=0)
    checks.append({"name":"compact_workspace_controls_and_disclosure","status":"PASS"})
    checks.append(verify_nes_model_library(process))

    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_activity(GAMELAB)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_activity(MODEL)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_activity(DASH)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_activity(MAIN)
    checks.append({"name": "back_stack_single_package", "status": "PASS"})

    accessibility_after = adb("shell", "settings", "get", "secure",
                              "enabled_accessibility_services").strip()
    if accessibility_after != accessibility_before:
        raise RuntimeError("Opening ModelLab/GameLab changed Android Accessibility settings")
    checks.append({"name": "no_accessibility_settings_mutation", "status": "PASS"})

    report = {
        "schema": "localpilot-unified-device-ui-test-v1",
        "appId": PACKAGE,
        "emulatorOnly": True,
        "singleProcess": True,
        "separateGameLabInstalled": False,
        "separateModelLabInstalled": False,
        "checks": checks,
        "harnessNavigation": HARNESS_NAVIGATION[-8:],
        "realGameMotion": "NOT_TESTED",
        "modelGeneration": "NOT_TESTED",
        "physicalAndroidTest": "NOT_VERIFIED",
        "permanentReleaseSigner": "NOT_VERIFIED",
        "releaseReady": False
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n",
                      encoding="utf-8")
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        result = verify(args.apk, args.output)
    except (OSError, RuntimeError, ET.ParseError, subprocess.TimeoutExpired) as error:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        try:
            if is_emulator():
                write_failure_diagnostics(args.output, error)
        except (OSError, RuntimeError, subprocess.TimeoutExpired):
            pass
        args.output.write_text(json.dumps({
            "schema": "localpilot-unified-device-ui-test-v1",
            "result": "FAIL", "reason": str(error)[:500],
            "releaseReady": False}, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8")
        raise SystemExit("UNIFIED_DEVICE_UI_SMOKE_FAIL: " + str(error))
    print("UNIFIED_DEVICE_UI_SMOKE_PASS checks=" + str(len(result["checks"])) +
          "; PHYSICAL DEVICE NOT VERIFIED; NOT A STABLE RELEASE")


if __name__ == "__main__":
    main()
