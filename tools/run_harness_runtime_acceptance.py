#!/usr/bin/env python3
"""Actual Android Application ownership and negative model admission, NOT inference."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import zipfile

PACKAGE='org.localpilot.android.dev.unified'

def command(*args, timeout=40):
    p=subprocess.run(args,capture_output=True,text=True,timeout=timeout)
    if p.returncode:raise RuntimeError((p.stdout+p.stderr)[-2000:])
    return p.stdout

def validate(e):
    if e.get('schema')!='localpilot-application-runtime-contract-v1' or e.get('result')!='ANDROID_CONTRACT_PASS':
        raise RuntimeError('Runtime contract failed: '+str(e.get('error','UNKNOWN')))
    for name in ('sameEngineAcrossActivityRecreation','sameCatalogAcrossScreens','missingModelFailsClosed','duplicateRequestRejected','stopRevokesPendingReply','syntheticObservationMetadata','modelLibraryLifecycle','modelLibraryBusyFailsClosed'):
        if e.get(name) is not True:raise RuntimeError('Missing contract proof: '+name)
    for name in ('inputAuthorityConsumed','nativeInferencePerformed','physicalDevice','releaseReady'):
        if e.get(name) is not False:raise RuntimeError('False inference/device claim: '+name)

def validate_biolab(e):
    b=e.get('bioLabAndroid')
    if not isinstance(b,dict) or b.get('result')!='ANDROID_BIOLAB_MEMORY_PASS':
        raise RuntimeError('Missing actual Android BioLab memory evidence')
    for name in ('realWebView','networkBlocked','singleStep','liveTicks','globalStop',
                 'nativeSaveRestore','activityRecreationRestore','corruptCheckpointRejected'):
        if b.get(name) is not True:raise RuntimeError('Missing BioLab proof: '+name)
    for name in ('processDeathVerified','physicalDevice','releaseReady'):
        if b.get(name) is not False:raise RuntimeError('Unsupported BioLab claim: '+name)
    ecology=b.get('ecology')
    if not isinstance(ecology,dict) or ecology.get('seed')!='alpha':
        raise RuntimeError('Missing deterministic BioLab ecology evidence')
    for name in ('foodStressClear','seedReproducible','tabPause'):
        if ecology.get(name) is not True:raise RuntimeError('Missing ecology proof: '+name)
    for name in ('savedTick','checkpointChars'):
        if type(b.get(name)) is not int or b[name]<=0:raise RuntimeError('Invalid BioLab measurement: '+name)
    for name in ('initialPopulation','peakSampledPopulation','allThreeStagesObservedByTick','batchElapsedMs'):
        if type(ecology.get(name)) is not int or ecology[name]<=0:raise RuntimeError('Invalid ecology measurement: '+name)
    if ecology['peakSampledPopulation']<=ecology['initialPopulation'] or ecology['allThreeStagesObservedByTick']>500:
        raise RuntimeError('Population growth/stage progression not proven')
    speed=ecology.get('batchTicksPerSecond')
    if type(speed) not in (int,float) or not 0<speed<100000:
        raise RuntimeError('Invalid WebView timing measurement')

def validate_cold_pair(before, after, observed_pid, stopped):
    if before.get('result')!='COLD_READY_FOR_HOST_KILL' or after.get('result')!='COLD_RESTORE_OBSERVED':
        raise RuntimeError('Incomplete BioLab cold-process proof')
    if type(observed_pid) is not int or observed_pid<=0 or before.get('pid')!=observed_pid or stopped is not True:
        raise RuntimeError('No observed live process termination')
    if type(after.get('pid')) is not int or after['pid']<=0 or after['pid']==observed_pid:
        raise RuntimeError('Cold restore did not use a new process')
    if before.get('savedTick')!=12 or after.get('savedTick')!=12 or after.get('autoRestorePaused') is not True:
        raise RuntimeError('Cold restore did not pause at saved tick')
    for key in ('savedSha256','nextSha256','storedSha256'):
        value=before.get(key)
        if not isinstance(value,str) or len(value)!=64 or any(c not in '0123456789abcdef' for c in value) or after.get(key)!=value:
            raise RuntimeError('Cold restore checksum mismatch: '+key)
    if after.get('physicalDevice') is not False or after.get('releaseReady') is not False:
        raise RuntimeError('Unsupported cold restore claim')
    return dict(result='ANDROID_BIOLAB_PROCESS_DEATH_PASS',processDeathVerified=True,oldPid=observed_pid,
                newPid=after['pid'],savedTick=12,continuedTick=13,autoRestorePaused=True,
                savedSha256=before['savedSha256'],nextSha256=before['nextSha256'],
                storedSha256=before['storedSha256'],physicalDevice=False,releaseReady=False)

def installed_version():
    package = command('adb','shell','dumpsys','package',PACKAGE)
    match = re.search(r'^\s*versionCode=(\d+)\b',package,re.MULTILINE)
    if not match:
        raise RuntimeError('Cannot read installed LocalPilot versionCode')
    return int(match[1])

def install_biolab_upgrade(apk):
    old=installed_version()
    command('adb','install','-r',str(apk),timeout=90)
    new=installed_version()
    if new<=old:
        raise RuntimeError('Expected a strictly higher installed versionCode')
    return {'oldVersionCode':old,'newVersionCode':new}

def cold_process_acceptance(directory, upgrade_apk=None):
    instrument=PACKAGE+'.test/org.localpilot.android.HarnessRuntimeAcceptanceInstrumentation'
    marker='INSTRUMENTATION_STATUS: biolab_cold_ready='
    save_log=directory/'biolab-cold-save.txt'
    with save_log.open('w') as log:
        with subprocess.Popen(['adb','shell','am','instrument','-w','-e','mode','biolab-cold-save',instrument],
                              stdout=log,stderr=subprocess.STDOUT) as process:
            try:
                deadline=time.monotonic()+60
                while True:
                    lines=save_log.read_text(errors='replace').splitlines()
                    ready=next((x[len(marker):] for x in lines if x.startswith(marker)),None)
                    if ready is not None:break
                    if process.poll() is not None or time.monotonic()>=deadline:
                        raise RuntimeError('No cold save receipt: '+str(lines[-6:]))
                    time.sleep(.25)
                before=json.loads(ready)
                pid=int(command('adb','shell','pidof',PACKAGE).strip())
                if before.get('pid')!=pid:raise RuntimeError('Prepared world not in observed live app process')
                command('adb','shell','am','force-stop',PACKAGE)
                deadline=time.monotonic()+10
                while True:
                    check=subprocess.run(['adb','shell','pidof',PACKAGE],capture_output=True,text=True,timeout=10)
                    if check.returncode==1 and not check.stdout.strip() and not check.stderr.strip():break
                    if check.returncode!=0 or time.monotonic()>=deadline:raise RuntimeError('App process did not terminate')
                    time.sleep(.2)
                process.wait(timeout=20)
            finally:
                if process.poll() is None:process.kill();process.wait(timeout=5)
    versions=install_biolab_upgrade(upgrade_apk) if upgrade_apk is not None else None
    raw=command('adb','shell','am','instrument','-w','-e','mode','biolab-cold-restore',instrument,timeout=90)
    (directory/'biolab-cold-restore.txt').write_text(raw)
    prefix='INSTRUMENTATION_RESULT: evidence_json='
    after=json.loads(next(line[len(prefix):] for line in raw.splitlines() if line.startswith(prefix)))
    proof=validate_cold_pair(before,after,pid,True)
    if versions is not None:
        proof.update(versions,result='ANDROID_BIOLAB_UPGRADE_PASS',upgradeDataPreserved=True)
    return proof

def research_acceptance(directory):
    instrument=PACKAGE+'.test/org.localpilot.android.HarnessRuntimeAcceptanceInstrumentation'
    raw=command('adb','shell','am','instrument','-w','-e','mode','biolab-research',instrument,timeout=360)
    (directory/'biolab-research.txt').write_text(raw)
    prefix='INSTRUMENTATION_RESULT: evidence_json='
    evidence=json.loads(next(line[len(prefix):] for line in raw.splitlines() if line.startswith(prefix)))
    if evidence.get('result')!='ANDROID_BIOLAB_RESEARCH_PASS':
        raise RuntimeError('Research UI acceptance failed: '+str(evidence.get('error','UNKNOWN')))
    for field in ('realWebView','connectStop','evaluateStop','complete','activeWorldUnchanged','candidateVerified','journalLinked'):
        if evidence.get(field) is not True:raise RuntimeError('Missing Android research proof: '+field)
    report=evidence['report']
    if report.get('autoActivate') is not False or report.get('promoted') is not False or report.get('lpbt2PpoEligible') is not False:
        raise RuntimeError('Unsafe research report')
    if evidence.get('physicalDevice') is not False or evidence.get('releaseReady') is not False:
        raise RuntimeError('Unsupported research device claim')
    return evidence

def main(apk, test_apk, output, upgrade_apk=None):
    if '1' not in [command('adb','shell','getprop',key).strip() for key in ('ro.kernel.qemu','ro.boot.qemu')]:
        raise RuntimeError('Isolated AVD required')
    source=command('git','rev-parse','HEAD').strip()
    with zipfile.ZipFile(apk) as z:
        if json.loads(z.read('assets/localpilot-source.json'))['sourceSha']!=source:raise RuntimeError('App and test source differ')
    if upgrade_apk is not None:
        with zipfile.ZipFile(upgrade_apk) as z:
            if json.loads(z.read('assets/localpilot-source.json'))['sourceSha']!=source:
                raise RuntimeError('Upgrade fixture source differs')
    command('adb','install','-r',str(apk),timeout=90)
    command('adb','install','-r','-t',str(test_apk),timeout=90)
    if upgrade_apk is not None:
        output.parent.mkdir(parents=True,exist_ok=True)
        proof=cold_process_acceptance(output.parent,upgrade_apk)
        proof.update(sourceSha=source,baselineApkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                     upgradeApkSha256=hashlib.sha256(upgrade_apk.read_bytes()).hexdigest(),
                     api=int(command('adb','shell','getprop','ro.build.version.sdk').strip()))
        output.write_text(json.dumps(proof,indent=2)+'\n')
        print('ANDROID_BIOLAB_UPGRADE_PASS '+json.dumps(proof))
        return
    raw=command('adb','shell','am','instrument','-w',PACKAGE+'.test/org.localpilot.android.HarnessRuntimeAcceptanceInstrumentation',timeout=300)
    output.parent.mkdir(parents=True,exist_ok=True);(output.parent/'instrumentation.txt').write_text(raw)
    prefix='INSTRUMENTATION_RESULT: evidence_json='
    evidence=json.loads(next(line[len(prefix):] for line in raw.splitlines() if line.startswith(prefix)))
    validate(evidence)
    validate_biolab(evidence)
    evidence['bioLabColdProcess']=cold_process_acceptance(output.parent)
    evidence['bioLabResearch']=research_acceptance(output.parent)
    evidence.update(sourceSha=source,apkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),testApkSha256=hashlib.sha256(test_apk.read_bytes()).hexdigest(),api=int(command('adb','shell','getprop','ro.build.version.sdk').strip()))
    output.write_text(json.dumps(evidence,indent=2)+'\n')
    print('APPLICATION_RUNTIME_ANDROID_CONTRACT_PASS '+json.dumps(evidence))

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--apk',type=Path,required=True);p.add_argument('--test-apk',type=Path,required=True);p.add_argument('--output',type=Path,required=True);p.add_argument('--upgrade-apk',type=Path);a=p.parse_args()
    try:main(a.apk,a.test_apk,a.output,a.upgrade_apk)
    except Exception as error:
        a.output.parent.mkdir(parents=True,exist_ok=True);a.output.write_text(json.dumps(dict(result='FAIL',error=str(error)[:1600],releaseReady=False))+'\n');raise
