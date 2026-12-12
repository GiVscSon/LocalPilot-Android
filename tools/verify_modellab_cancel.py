#!/usr/bin/env python3
"""Guard cancellation against JNI reset races and accidental game-input access."""
from pathlib import Path

cpp = Path("app/src/main/cpp/localpilot_embedded.cpp").read_text(encoding="utf-8")
runtime = Path("model-lab/src/main/java/org/localpilot/android/EmbeddedGgufRuntime.java").read_text(encoding="utf-8")
activity = Path("model-lab/src/main/java/org/localpilot/android/ModelLabActivity.java").read_text(encoding="utf-8")
manifest = Path("model-lab/src/main/AndroidManifest.xml").read_text(encoding="utf-8")

def check(value: bool, why: str):
    if not value:
        raise SystemExit("MODELLAB_CANCEL_CONTRACT_FAIL: " + why)

start = cpp.index("Java_org_localpilot_android_EmbeddedGgufRuntime_nativeResetInterrupt")
text = cpp.index("Java_org_localpilot_android_EmbeddedGgufRuntime_nativeInfer")
vision = cpp.index("Java_org_localpilot_android_EmbeddedGgufRuntime_nativeAnalyzeImage")
interrupt = cpp.index("Java_org_localpilot_android_EmbeddedGgufRuntime_nativeInterrupt")
check(start < text < vision < interrupt, "JNI symbols missing")
check("cancelled.store(false)" in cpp[:text], "fresh-worker reset missing")
check("cancelled.store(false)" not in cpp[text:interrupt],
      "native inference cleared a concurrent STOP request")
check("if(!cancelled.load()&&init(f.str()))" in cpp[text:vision],
      "text inference starts even when previously interrupted")
check("if(!cancelled.load()&&init(f.str())&&!cancelled.load())" in cpp[vision:interrupt],
      "vision can initialize despite interrupted request")
check("nativeResetInterrupt();" in runtime, "worker must reset cancellation once")
check(runtime.index("nativeResetInterrupt();",runtime.index("private void submit(")) <
      runtime.index("result=work.run();",runtime.index("private void submit(")),
      "native reset must precede inference")
check("if(cancelRequested.get())" in runtime, "worker must honor cancellation")
check("cancelRequested.set(false);" in runtime and
      "busy.set(false);" in runtime, "worker must release cancellation state")
check("engine.requestCancel()" in activity, "user cannot stop inference")
check("BIND_ACCESSIBILITY_SERVICE" not in manifest and
      "SYSTEM_ALERT_WINDOW" not in manifest, "ModelLab must remain isolated")
print("MODELLAB_CANCEL_CONTRACT_PASS checks=10")

app_runtime=Path("app/src/main/java/org/localpilot/android/EmbeddedGgufRuntime.java").read_text(encoding="utf-8")
check("private static native void nativeResetInterrupt();" in app_runtime,
      "embedded LocalPilot adapter missing native reset declaration")
check("private void prepareNativeInference()" in app_runtime,
      "embedded LocalPilot adapter has no safe request start")
# The unified APK has five embedded jobs including DOS LIVE, two manual ModelLab jobs
# and one bounded console-agent inference job. Every entrypoint must reset
# only at job start and re-check STOP before entering JNI.
check("public void proposeNesButton(" in app_runtime,
      "bounded console-agent inference entrypoint missing")
import re
entries = ("text", "image", "proposeNesButton", "selfTest", "commentRu", "ask", "adviseStrategy", "analyzeImage")
for name in entries:
    methods = re.findall(r"public void "+name+r"\([^)]*\)\s*\{(.*?)(?=\n public |\n  public |\Z)", app_runtime, flags=re.S)
    jobs = [m for m in methods if "prepareNativeInference();" in m]
    check(len(jobs)==1, name+" needs one prepared inference job")
    job = jobs[0]
    call = re.search(r"native(?:Infer|AnalyzeImage)\(", job)
    check(call is not None and job.index("prepareNativeInference();") < call.start(), name+" must prepare before JNI")
check(app_runtime.count("prepareNativeInference();")==len(entries),
      "not every embedded or unified inference job resets stale cancellation")
check("if(closed||cancelRequested.get()){\n   nativeInterrupt();" in app_runtime,
      "unified engine must re-interrupt when STOP races with JNI reset")
check("public synchronized boolean requestCancel()" in app_runtime and
      "cancelRequested.set(true);" in app_runtime,
      "in-app ModelLab STOP must interrupt the active native worker")
check("NATIVE_JOB_ACTIVE.compareAndSet(false,true)" in app_runtime,
      "both embedded and unified jobs must share a process-global native lock")
print("EMBEDDED_GGUF_CANCEL_COMPAT_PASS checks=22")
