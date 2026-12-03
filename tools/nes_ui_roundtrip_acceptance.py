#!/usr/bin/env python3
"""Visible NES button acceptance and bounded, diagnostic action timings."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import time
import xml.etree.ElementTree as ET
import zipfile

import unified_in_app_smoke as ui
from nes_autoplay_resume_acceptance import checkpoint
from run_g2_direct_gguf_acceptance import picker_select_fixture
from run_real_nes_vision_acceptance import ROM_SHA, observe_saved_void_lancer, verified_manual_checkpoint

LABELS = ('Игра', 'Агент', 'Ручное', 'Сохранить', 'Модели', 'STOP')
ANR = ("isn't responding", "is not responding")
MANUAL = re.compile(r'epoch=(\d+) button=START before=(\d+) after=(\d+) hash=(\d+)')
RESUMED = re.compile(r'Сохранение загружено · кадр (\d+) · действия')


def nearest_rank(samples, quantile):
    if not samples or not 0 < quantile <= 1 or any(
            not math.isfinite(x) or x < 0 for x in samples):
        raise ValueError('Invalid timing samples')
    return sorted(samples)[math.ceil(len(samples)*quantile)-1]


def exact(xml, label, clickable=False):
    for n in ET.fromstring(xml).iter('node'):
        if label.casefold() not in (n.get('text','').strip().casefold(),
                                     n.get('content-desc','').strip().casefold()):
            continue
        if n.get('enabled') == 'false' or clickable and n.get('clickable') != 'true':
            continue
        box = ui.BOUNDS.fullmatch(n.get('bounds',''))
        if box:
            x,y,X,Y = map(int,box.groups())
            if x < X and y < Y:
                return (x+X)//2,(y+Y)//2
    return None


def fresh_labels():
    xml = ui.dump_ui()
    values = [n.get('text', '') for n in ET.fromstring(xml).iter('node')]
    if any(kind in label.casefold() for kind in ANR for label in values):
        raise RuntimeError('Android ANR obscured expected in-app behavior')
    return xml,values


def press(xml, label, *, clickable=False, hold=None):
    point = exact(xml, label, clickable)
    if point is None:
        raise RuntimeError('Visible enabled control missing: '+label)
    x,y = map(str,point)
    if hold:
        ui.adb('shell','input','swipe',x,y,x,y,str(hold))
    else:
        ui.adb('shell','input','tap',x,y)


def until(read, predicate, what, seconds=50):
    deadline = time.monotonic()+seconds
    while time.monotonic() < deadline:
        value = read()
        if predicate(value):
            return value
        time.sleep(.2)
    raise RuntimeError('No confirmed '+what)


def await_label(prefix):
    return until(fresh_labels,lambda result:any(x.startswith(prefix) for x in result[1]),prefix)


def compare_restored(first, second, restored_frame):
    for key in ('romSha256','frame','observation'):
        if first[key] != second[key]:
            raise ValueError('Restored/STOP checkpoint differs in '+key)
    if restored_frame != first['frame'] or first['romSha256'] != ROM_SHA:
        raise ValueError('Restore did not report the saved frame of pinned ROM')


def run(apk, rom, out, count):
    if not ui.is_emulator() or ui.adb('shell','getprop','ro.product.cpu.abi').strip() != 'x86_64':
        raise RuntimeError('Isolated x86_64 emulator required')
    api = int(ui.adb('shell','getprop','ro.build.version.sdk').strip())
    rom_sha = hashlib.sha256(rom.read_bytes()).hexdigest()
    if api != 35 or rom_sha != ROM_SHA:
        raise RuntimeError('Pinned public ROM and Android 35 required')
    sha = hashlib.sha256(apk.read_bytes()).hexdigest()
    with zipfile.ZipFile(apk) as a:
        source = json.loads(a.read('assets/localpilot-source.json'))['sourceSha']
    ui.adb('install','-r',str(apk),timeout=120)
    actual = ui.adb('shell','pm','path',ui.PACKAGE).strip().removeprefix('package:')
    if not actual.startswith('/data/app/') or ui.adb('shell','sha256sum',actual).split()[0] != sha:
        raise RuntimeError('Unexpected signed test APK')
    name = 'LOCALPILOT_CI_ONLY_VOIDLANCER.nes'
    ui.adb('push',str(rom),'/sdcard/Download/'+name)
    report = dict(result='RUNNING', sourceSha=source, apkSha256=sha, romSha256=rom_sha,
                  androidApi=api, physicalDevice=False, releaseReady=False,
                  timingScope='Host elapsed: ADB input to observable confirmation, includes polling and transport',
                  measuredRounds=count, rounds=[], mediansAreDeviceLatency=False)

    def write():
        out.parent.mkdir(parents=True,exist_ok=True)
        out.write_text(json.dumps(report,indent=2)+'\n')

    def ms(start):
        return round((time.monotonic_ns()-start)/1_000_000,2)

    try:
        ui.adb('shell','am','start','-W','-n',ui.PACKAGE+'/'+ui.MAIN)
        ui.wait_activity(ui.MAIN)
        ui.tap_text('Рабочее окно · игра и агент')
        ui.wait_activity(ui.NES)
        pid = ui.one_process()
        def starts():
            return MANUAL.findall(ui.adb('shell','logcat','--pid='+pid,'-d','-s','LocalPilotManual:I','*:S'))
        for index in range(count):
            xml,_ = fresh_labels()
            if any(exact(xml,label,True) is None for label in LABELS):
                raise RuntimeError('Visible enabled NES control set is incomplete')
            press(xml,'Игра',clickable=True)
            menu,_ = await_label('Открыть .nes')
            if exact(menu,'Продолжить сохранение') is None:
                raise RuntimeError('Missing restore menu option')
            press(menu,'Открыть .nes')
            picker_select_fixture(name)
            ui.wait_activity(ui.NES)
            game = until(fresh_labels,lambda v: exact(v[0],'NES START button') is not None,'START button')[0]
            prior = starts()
            stamp = time.monotonic_ns()
            press(game,'NES START button',hold=450)
            done = until(starts,lambda x:len(x)>len(prior),'manual START receipt')
            start_ms = ms(stamp)
            if done[:-1] != prior or len(done) != len(prior)+1:
                raise RuntimeError('START receipt missing or duplicated')
            stamp = time.monotonic_ns()
            press(game,'Сохранить',clickable=True)
            await_label('Прогресс сохранён · NES кадр')
            save_ms = ms(stamp)
            first = checkpoint(observe_machine=observe_saved_void_lancer)
            action = verified_manual_checkpoint(first,done[-1])
            press(game,'Игра',clickable=True)
            menu,_ = await_label('Продолжить сохранение')
            stamp = time.monotonic_ns()
            press(menu,'Продолжить сохранение')
            restored,labels = await_label('Сохранение загружено · кадр ')
            restore_ms = ms(stamp)
            frames = [int(m[1]) for label in labels if (m:=RESUMED.match(label))]
            if len(frames) != 1:
                raise RuntimeError('Missing unique restore result')
            press(restored,'STOP',clickable=True)
            stopped,_ = until(fresh_labels,lambda v:any('освобождение JS-ввода подтверждено' in x for x in v[1]),'STOP input release')
            press(stopped,'Сохранить',clickable=True)
            await_label('Прогресс сохранён · NES кадр')
            second = checkpoint(observe_machine=observe_saved_void_lancer)
            compare_restored(first,second,frames[0])
            if ui.one_process() != pid:
                raise RuntimeError('App process changed')
            report['rounds'].append(dict(round=index+1, startMs=start_ms, saveMs=save_ms,
                                         restoreMs=restore_ms, savedFrame=frames[0],
                                         epoch=action['epoch'], stopStable=True))
            write()
        report['timingMs'] = {key:dict(p50=nearest_rank([r[key] for r in report['rounds']],.50),
                                       p95=nearest_rank([r[key] for r in report['rounds']],.95),
                                       samples=count)
                              for key in ('startMs','saveMs','restoreMs')}
        report['result']='ANDROID_NES_VISIBLE_ROUNDTRIP_PASS'
    except (Exception, KeyboardInterrupt) as error:
        report['result']='FAIL'
        report['failure']=type(error).__name__+': '+str(error)[:1000]
        write()
        raise
    write()
    print(report['result']+' '+json.dumps(report))


if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--apk',required=True,type=Path)
    cli.add_argument('--rom',required=True,type=Path)
    cli.add_argument('--output',type=Path,default=Path('nes-ui-evidence/report.json'))
    cli.add_argument('--rounds',type=int,choices=range(3,8),default=5)
    args=cli.parse_args()
    try:
        run(args.apk,args.rom,args.output,args.rounds)
    except Exception as error:
        ui.write_failure_diagnostics(args.output,error)
        raise
