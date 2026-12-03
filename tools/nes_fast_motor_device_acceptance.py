#!/usr/bin/env python3
"""Prove one explicit CPU chord in the real Android JSNES, no ModelLab or training."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import time
import zipfile

import unified_in_app_smoke as ui
from nes_autoplay_resume_acceptance import checkpoint
from run_g2_direct_gguf_acceptance import picker_select_fixture
from run_real_nes_vision_acceptance import (
    ROM_SHA, observe_saved_void_lancer, require_model_controls_idle,
    start_game_manually_for_vision, wait_nes_label,
)

LABEL="Проверить CPU-шаг RIGHT+A"
EXTRA="org.localpilot.shared.FAST_MOTOR_FIXTURE"
MARKER=re.compile(r'epoch=(\d+) button=(RIGHT\+A) before=(\d+) beforeHash=(\d+) '
                  r'after=(\d+) afterHash=(\d+) x0=(\d+) x1=(\d+) '
                  r'shots0=(\d+) shots1=(\d+) bullets0=(\d+) bullets1=(\d+)')


def verify_receipt(line, entry):
    match=MARKER.search(line)
    if not match:
        raise ValueError("Missing complete fast step receipt")
    epoch,button,start,h0,end,h1,x0,x1,s0,s1,b0,b1=match.groups()
    start,end,x0,x1,s0,s1,b0,b1=map(int,(start,end,x0,x1,s0,s1,b0,b1))
    if (epoch!=entry["epoch"] or start!=entry["frame"] or h0!=entry["frameHash"] or
            not 0<int(h1)<=0xffffffff or h1==h0 or end-start!=16 or
            x0!=entry["x"] or not 0<=x0<x1<=255 or
            not 0<=s0<=255 or not 0<=s1<=255 or not 0<=b0<=8 or not 0<=b1<=8 or
            s0==s1 and b1<=b0):
        raise ValueError("No matching checkpoint, fresh frame, movement and firing")
    return dict(epoch=epoch,button=button,beforeFrame=start,beforeHash=h0,afterFrame=end,afterHash=h1,
                xBefore=x0,xAfter=x1,shotsBefore=s0,shotsAfter=s1,bulletsBefore=b0,bulletsAfter=b1)


def verify_post_stop(saved,row):
    game=saved["observation"]
    if (saved["romSha256"]!=ROM_SHA or saved["frame"]!=row["afterFrame"] or
            str(saved["hash"]&0xffffffff)!=row["afterHash"] or
            game["state"]!=1 or game["x"]!=row["xAfter"] or game["shots"]!=row["shotsAfter"]):
        raise ValueError("STOP/save did not preserve the independently inspected CPU step")


def own_observer(rom_sha,machine):
    d=observe_saved_void_lancer(rom_sha,machine)
    d["shots"]=machine["cpu"]["mem"][0x26]
    return d


def run(apk,rom,out):
    if not ui.is_emulator() or ui.adb("shell","getprop","ro.product.cpu.abi").strip()!="x86_64":
        raise RuntimeError("Only isolated x86 Android fixture is authorized")
    api=int(ui.adb("shell","getprop","ro.build.version.sdk"))
    if api!=35 or hashlib.sha256(rom.read_bytes()).hexdigest()!=ROM_SHA:
        raise RuntimeError("Expected API35 and exact public VOID LANCER")
    out.parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(apk) as z:
        source=json.loads(z.read("assets/localpilot-source.json"))["sourceSha"]
    ui.adb("install",str(apk),timeout=120)
    ui.adb("shell","am","start","-W","-n",ui.PACKAGE+"/"+ui.MAIN,"--ez",EXTRA,"true")
    ui.wait_activity(ui.MAIN)
    ui.tap_text("Рабочее окно · игра и агент");ui.wait_activity(ui.NES)
    pid=ui.one_process()
    if not ui.target_bounds(ui.dump_ui(),LABEL):
        raise RuntimeError("Explicit fast fixture button is absent")
    name="LOCALPILOT_CI_ONLY_VOIDLANCER.nes"
    ui.adb("push",str(rom),"/sdcard/Download/"+name,timeout=60)
    ui.tap_text("Игра",swipes=0);ui.tap_text("Открыть .nes",swipes=0)
    picker_select_fixture(name);ui.wait_activity(ui.NES)
    entry=start_game_manually_for_vision(pid,out)
    ui.tap_text(LABEL,swipes=0)
    wait_nes_label("CPU-шаг: движение и выстрел подтверждены")
    def capture():
        logs=ui.adb("shell","logcat","--pid="+pid,"-d","-s","LocalPilotFastMotor:I","*:S")
        return [s for s in logs.splitlines() if MARKER.search(s)]
    receipts=capture()
    if len(receipts)!=1:
        raise RuntimeError("Not exactly one real fast motor receipt")
    row=verify_receipt(receipts[0],entry)
    ui.tap_text("STOP",swipes=0);wait_nes_label("освобождение JS-ввода подтверждено")
    time.sleep(1)
    if capture()!=receipts:
        raise RuntimeError("More fast moves were recorded after STOP")
    require_model_controls_idle(pid)
    ui.tap_text("Сохранить",swipes=0)
    wait_nes_label("Прогресс сохранён · NES кадр "+str(row["afterFrame"]))
    saved=checkpoint(observe_machine=own_observer)
    verify_post_stop(saved,row)
    receipt=dict(result="ANDROID_REAL_ROM_FAST_STEP_PASS",sourceSha=source,
                 apkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),romSha256=ROM_SHA,
                 entry=entry,step=row,saveSha256=saved["saveSha256"],androidApi=api,abi="x86_64",
                 physicalDevice=False,realtimeProven=False,noModelInference=True,
                 stableAfterStop=True,reward=None,releaseReady=False)
    out.write_text(json.dumps(receipt,indent=2)+"\n")
    print("ANDROID_REAL_ROM_FAST_STEP_PASS "+json.dumps(receipt),flush=True)


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--apk",required=True,type=Path)
    p.add_argument("--rom",required=True,type=Path)
    p.add_argument("--output",type=Path,default=Path("fast-motor-evidence/report.json"))
    a=p.parse_args()
    try:
        run(a.apk,a.rom,a.output)
    except Exception as error:
        ui.write_failure_diagnostics(a.output,error)
        raise
