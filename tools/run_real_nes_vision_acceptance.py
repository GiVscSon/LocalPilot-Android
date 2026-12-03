#!/usr/bin/env python3
"""Real VOID LANCER + pinned GGUF, using verified ROM state and visible NES UI.

No educational scene, synthetic model answer, substituted policy, or guessed
reward. Model-to-input/frame evidence is distinct from game score or victory.
"""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path
import time
import xml.etree.ElementTree as ET
import zipfile
import urllib.request
import bundle_optional_models as models
import unified_in_app_smoke as ui
from run_g2_direct_gguf_acceptance import import_picker_file, picker_select_fixture, wait_library_result, click_exact
from run_harness_runtime_acceptance import command, PACKAGE
from harness_student_device_acceptance import private_file, EvidencePending
from nes_autoplay_resume_acceptance import checkpoint

def bundled_profile(repository,filename):
    return repository,filename,models.PINNED_REVISIONS[repository],models.PINNED_FILES[filename]

MODEL_PROFILES={
    # Existing pinned ModelLab GGUF, verified on real Android NES in PR #195.
    # This is llama.cpp inference, not a native MNN engine or vision inference.
    'pocket':('taobao-mnn/MNN-Pocket-0.3B-GGUF','MNN-Pocket-0.3B-Instruct-Q4_1.gguf',
              '791b7e92fa790a5ca5bbd7604feb1ce1d2429d14',
              (191896672,'a281c127e388b16537fd3f5d31ab32d3f87739e6dc514ac1093c80d9eac8d097')),
    'lfmvl450':bundled_profile('LiquidAI/LFM2.5-VL-450M-GGUF','LFM2.5-VL-450M-Q4_0.gguf'),
    'qwen35':bundled_profile('ggml-org/Qwen3.5-0.8B-GGUF','Qwen3.5-0.8B-Q4_0.gguf'),
    'lfm350':bundled_profile('LiquidAI/LFM2.5-350M-GGUF','LFM2.5-350M-Q4_0.gguf'),
    # Reviewed on-demand pin; does not add weights to the bundled APK budget.
    'lfm1200':('LiquidAI/LFM2.5-1.2B-Instruct-GGUF','LFM2.5-1.2B-Instruct-Q4_0.gguf',
               '8ed288026e23958ad9dfa92d53ed773a8eee7125',
               (695751488,'2ea801949d760cdf1a2cc04a54262c22c3c0c54f0769d57760c9adeb0e59233f')),
}

PROJECTOR = "mmproj-LFM2.5-VL-450m-Q8_0.gguf"

def select_model(profile):
    global MODEL_PROFILE,REPO,MODEL,REVISION,FILES
    REPO,MODEL,REVISION,spec=MODEL_PROFILES[profile]
    MODEL_PROFILE=profile
    FILES={MODEL:spec}
    if profile=="lfmvl450":FILES[PROJECTOR]=models.PINNED_FILES[PROJECTOR]

select_model('qwen35')
ROM='VOID-LANCER-v1.0.0.nes'
ROM_SHA='5eb801aca68131a3d17fa82d8901d46f6098b878d1e00cd1c47d00c001c2405a'
ROM_URL='https://github.com/Riyoway/void-lancer-nes/releases/download/v1.0.0/'+ROM
GAME_LEDGER='files/console-ai-user-rom-v1.log'
INFERENCE_LEDGER='files/harness-model-execution-v1.log'
LEDGER_LIMIT=262144

def prepare(directory):
    directory.mkdir(parents=True,exist_ok=True)
    revision=REVISION
    for name in FILES:
        size,digest=FILES[name];path=directory/name
        if path.is_file() and path.stat().st_size==size and hashlib.sha256(path.read_bytes()).hexdigest()==digest:continue
        with models.get(models.BASE+'/'+REPO+'/resolve/'+revision+'/'+name) as source,path.open('wb') as out:
            actual,amount=models.sha_stream(source,out,limit=size)
        if (actual,amount)!=(digest,size):raise RuntimeError('Pinned game model download mismatch')
    path=directory/ROM
    if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest()!=ROM_SHA:
        with urllib.request.urlopen(ROM_URL,timeout=60) as source:raw=source.read(40977)
        if len(raw)!=40976 or hashlib.sha256(raw).hexdigest()!=ROM_SHA:raise RuntimeError('Real ROM SHA/size differs')
        path.write_bytes(raw)

def verified_generic_rows(raw, model_sha):
    result=[]
    for line in raw.decode().splitlines():
        body,checksum=line.rsplit('|',1)
        if hashlib.sha256(body.encode()).hexdigest()!=checksum:raise ValueError('Generic journal checksum')
        parts=body.split('|',9)
        if len(parts)!=10 or parts[0]!='NES_USER_ROM_V2' or parts[1]!=ROM_SHA or parts[4]!=model_sha or parts[5:7]!=['RETRO_EMULATED','NULL']:
            raise ValueError('Wrong ROM/model/provenance or fabricated reward')
        before=parse_game_state(parts[7]);after=parse_game_state(parts[8])
        trial,inner=parts[9].rsplit('|',1)
        if hashlib.sha256(trial.encode()).hexdigest()!=inner:raise ValueError('Trial checksum')
        p=trial.split('|')
        if len(p)!=9 or p[2]!='USER_ROM' or not valid_game_button(p[3]) or int(p[5])-int(p[4])!=16:raise ValueError('Wrong real-game step')
        result.append(dict(epoch=parts[2],modelId=parts[3],button=p[3],beforeFrame=int(p[4]),afterFrame=int(p[5]),beforeHash=p[6],afterHash=p[7],status=p[8],
                           gameBefore=before,gameAfter=after,semanticControl=confirms_control(p[3],before,after)))
    return result

def verified_feedback_links(rows):
    """One uninterrupted stepped episode: the next decision consumes the prior result."""
    if len(rows)<2:raise ValueError('Feedback requires at least two verified transitions')
    links=[]
    for previous,current in zip(rows,rows[1:]):
        if (not previous['epoch'] or previous['epoch']!=current['epoch'] or
                not previous['modelId'] or previous['modelId']!=current['modelId']):
            raise ValueError('Feedback changed game session or imported model')
        if (previous['afterFrame']!=current['beforeFrame'] or
                int(previous['afterHash'])==0 or previous['afterHash']!=current['beforeHash'] or
                previous['gameAfter']!=current['gameBefore']):
            raise ValueError('Feedback break after frame '+str(previous['afterFrame'])+
                             ': next decision did not consume previous result')
        links.append(dict(frame=current['beforeFrame'],frameHash=current['beforeHash']))
    return links

def parse_game_state(text):
    values=[int(x) for x in text.split(',')]
    keys=('state','x','y','lives','bombs','stage','score','kills','shots','bullets')
    maxima=(3,255,255,9,9,3,999999,255,255,8)
    if len(values) not in (10,14) or any(x<0 or x>limit for x,limit in zip(values[:10],maxima)):raise ValueError('Missing or impossible actual game state')
    result=dict(zip(keys,values[:10]))
    if len(values)==14:
        for name,(x,y) in zip(('nearestEnemy','nearestHostileBullet'),(values[10:12],values[12:14])):
            if not ((x,y)==(-1,-1) or 0<=x<=255 and 0<=y<=255):raise ValueError('Invalid real-game object coordinates')
            result[name]=None if x==-1 else dict(x=x,y=y)
    return result

def valid_game_button(button):
    if button in ('A','B','UP','DOWN','LEFT','RIGHT','START','SELECT','WAIT'):return True
    keys=button.split('+')
    if not 2<=len(keys)<=4:return False
    ranks={'UP':0,'DOWN':0,'LEFT':1,'RIGHT':1,'A':2,'B':3}
    order=[ranks.get(key,-1) for key in keys]
    return all(rank>=0 for rank in order) and all(a<b for a,b in zip(order,order[1:]))

def confirms_control(button,before,after):
    if not valid_game_button(button):return False
    if '+' in button:return any(confirms_control(key,before,after) for key in button.split('+'))
    if button=='START':return before['state']==0 and after['state']==1 or before['state'] in (2,3) and after['state']==0
    if before['state']!=1 or after['state']!=1:return False
    return {'LEFT':after['x']<before['x'],'RIGHT':after['x']>before['x'],
            'UP':after['y']<before['y'],'DOWN':after['y']>before['y'],
            'A':after['shots']!=before['shots'] or after['bullets']>before['bullets'],
            'B':after['bombs']<before['bombs']}.get(button,False)

def verified_game_progress(row):
    before,after=row['gameBefore'],row['gameAfter']
    if before['state']!=1:return False
    return after['state']==3 or after['state']==1 and (after['score']>before['score'] or after['kills']>before['kills'])

def correlate_inference(raw, rows, model_sha):
    calls=[]
    for line in raw.decode().splitlines():
        body,checksum=line.rsplit('|',1)
        if hashlib.sha256(body.encode()).hexdigest()!=checksum:raise ValueError('Inference checksum')
        p=body.split('|')
        if len(p)!=8 or p[0]!='NES_MODEL_INFERENCE_V1':raise ValueError('Inference schema')
        elapsed=int(p[5])
        if elapsed<0:raise ValueError('Invalid measured inference duration')
        if p[2]==model_sha:calls.append((p[1],int(p[3]),p[4],p[6],elapsed))
    for row in rows:
        matches=[c for c in calls if c[:4]==(row['modelId'],row['beforeFrame'],row['beforeHash'],row['button'])]
        if len(matches)!=1:
            raise ValueError('Game action lacks an exact model/frame/hash match')
        row['inferenceElapsedMs']=matches[0][4]
    return len(calls)

def verified_tool_calls(raw,rows,model_sha):
    calls=re.findall(r'chosen=(nes_start|nes_press|nes_wait|agent_stop) button=([A-Z+]+) frames=(\d+) frame=(\d+) hash=(\d+) model=([0-9a-f]{64})',raw)
    result=[]
    for row in rows:
        matches=[c for c in calls if (int(c[3]),c[4],c[1],c[5])==(row['beforeFrame'],row['beforeHash'],row['button'],model_sha)]
        if len(matches)!=1:raise ValueError('Action lacks a unique actual model tool invocation')
        name,button,frames,frame,hash_,sha=matches[0]
        expected='nes_wait' if button=='WAIT' else 'nes_start' if row['gameBefore']['state']!=1 and button=='START' else 'nes_press'
        if name!=expected or int(frames)!=16 or row['gameBefore']['state']!=1 and name=='nes_press':
            raise ValueError('Tool precondition or frame arguments differ from actual transition')
        if row['gameBefore']['state']==1 and button in ('START','SELECT'):
            raise ValueError('Playing tool cannot use known inactive menu controls')
        result.append(dict(tool=name,button=button,frames=int(frames),beforeFrame=int(frame),beforeHash=hash_,modelSha256=sha))
    return result

def verified_controller_settings(raw,profile,minimum_calls):
    expected={
        'pocket':('REQUESTED',0.0,20,0.8,1.18,0.0),
        'lfmvl450':('REQUESTED',0.0,20,0.8,1.18,0.0),
        'qwen35':('QWEN35_TEXT',1.0,20,1.0,1.0,2.0),
        'lfm350':('LFM2_TEXT',0.1,50,1.0,1.05,0.0),
        'lfm1200':('LFM2_TEXT',0.1,50,1.0,1.05,0.0),
    }[profile]
    matches=re.findall(r'controller_sampler=(\w+) temperature=([0-9.]+) top_k=(\d+) top_p=([0-9.]+) repeat=([0-9.]+) presence=([0-9.]+) seed=(\d+)',raw)
    records=[]
    for name,temp,top_k,top_p,repeat,presence,seed in matches:
        actual=(name,float(temp),int(top_k),float(top_p),float(repeat),float(presence))
        if actual!=expected:raise ValueError('Actual native sampling differs from selected model preset')
        records.append(dict(profile=name,temperature=float(temp),topK=int(top_k),topP=float(top_p),repeat=float(repeat),presence=float(presence),seed=int(seed)))
    if minimum_calls<1 or len(records)<minimum_calls:
        raise ValueError('Missing actual native sampling calls')
    if profile in ('pocket','lfmvl450'):
        # Native greedy decoding has no stochastic seed. Seed=0 is a truthful
        # receipt, not 3 independent RNG streams; model snapshots still differ.
        greedy=re.findall(r'controller_sampler=REQUESTED [^\n]*seed=0 greedy=1',raw)
        if len(greedy)<minimum_calls or any(x['seed']!=0 for x in records):
            raise ValueError('Missing actual greedy controller sampling receipts')
    elif len({x['seed'] for x in records})!=len(records):
        raise ValueError('Replayed stochastic sampling seed')
    return records

def verify_game_pixels(observation,native,rows):
    actual=re.findall(r'profile=(\w+) frame=(\d+) hash=(\d+)',observation)
    if not actual or any(profile!='GAME_PIXELS' for profile,_,_ in actual):
        raise ValueError('Observed model input is not exclusively the GAME_PIXELS route')
    for row in rows:
        if actual.count(('GAME_PIXELS',str(row['beforeFrame']),row['beforeHash']))!=1:
            raise ValueError('Vision observation is missing the exact game frame or hash')
    prefill=re.findall(r'phase=vision_prefill event=end elapsed_ms=(\d+)',native)
    if not rows or len(prefill)<len(rows):
        raise ValueError('Missing actual image prefill timings for committed moves')
    return [int(value) for value in prefill]

def exact_stop_phases(raw,frame,frame_hash):
    rows=re.findall(r'phase=(REQUESTED|FINISHED) frame=(\d+) hash=(\d+)(?=\s|$)',raw)
    return [phase for phase, observed, digest in rows if (int(observed),digest)==(frame,frame_hash)]

def verify_pocket_inflight_stop(pid,rows,before,output):
    """Press public STOP only after the next model call visibly entered native decoding."""
    point=ui.target_bounds(ui.dump_ui(),'STOP')
    if point is None:raise RuntimeError('No visible STOP during real NES session')
    frame,frame_hash=rows[-1]['afterFrame'],rows[-1]['afterHash']
    prefix=('shell','logcat','--pid='+pid,'-d','-s')
    # Emulator prefill alone has taken ~20 s before the sampler receipt.
    # This is an observation deadline, not a change to runtime STOP or TTL.
    deadline=time.monotonic()+40
    while time.monotonic()<deadline:
        logs=ui.adb(*prefix,'LocalPilotObservation:I','LocalPilotNative:I','*:S')
        if (f'profile=GAME_RAM frame={frame} hash={frame_hash} ' in logs
                and logs.count('controller_sampler=')>len(rows)):
            break
        time.sleep(.25)
    else:raise RuntimeError('STOP test did not observe the next native inference in flight')
    if private_file('files/console-ai-user-rom-v1.log',262144)!=before:
        raise RuntimeError('A further transition already completed before the in-flight STOP tap')
    if ui.one_process()!=pid:raise RuntimeError('NES process changed before STOP')
    ui.wait_activity(ui.NES,seconds=3)
    ui.adb('shell','input','tap',str(point[0]),str(point[1]))
    deadline=time.monotonic()+25
    while time.monotonic()<deadline:
        logs=ui.adb(*prefix,'LocalPilotNesStop:I','*:S')
        phases=exact_stop_phases(logs,frame,frame_hash)
        if phases==['REQUESTED','FINISHED']:break
        if phases not in ([],['REQUESTED']):raise RuntimeError('Unordered or duplicate STOP receipts')
        time.sleep(.25)
    else:raise RuntimeError('STOP did not cancel and settle the next native inference')
    ui.wait_activity(ui.NES,seconds=3)
    if ui.one_process()!=pid:raise RuntimeError('STOP replaced the app process')
    labels=' '.join(n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node'))
    if 'освобождение JS-ввода подтверждено' not in labels:
        raise RuntimeError('STOP did not confirm release of game controls')
    if private_file('files/console-ai-user-rom-v1.log',262144)!=before:
        raise RuntimeError('Action completed after in-flight STOP')
    receipt=dict(frame=frame,frameHash=frame_hash,phases=phases,oneProcess=True,ledgerUnchanged=True)
    (output.parent/'inflight-stop.json').write_text(json.dumps(receipt,indent=2)+'\n')
    return receipt

def verified_resume_link(saved, previous, current):
    """Match the signed save hash to the unsigned hash of the two game receipts."""
    saved_hash=str(saved['hash'] & 0xffffffff)
    if saved['romSha256']!=ROM_SHA or saved_hash=='0':
        raise ValueError('Saved ROM or frame hash did not match VOID LANCER')
    if (saved['frame']!=previous['afterFrame'] or saved_hash!=previous['afterHash'] or
            saved['frame']!=current['beforeFrame'] or saved_hash!=current['beforeHash']):
        raise ValueError('Resumed agent must use the exact saved frame, not a fresh ROM')
    if (not previous['epoch'] or not current['epoch'] or previous['epoch']==current['epoch'] or
            not previous['modelId'] or previous['modelId']!=current['modelId'] or
            previous['gameAfter']!=current['gameBefore'] or current['gameBefore']['state']!=1):
        raise ValueError('Resume changed model/game state or re-used the old epoch')
    return dict(frame=saved['frame'],frameHash=saved_hash,score=current['gameBefore']['score'],
                previousEpoch=previous['epoch'],resumedEpoch=current['epoch'],
                modelId=current['modelId'],saveSha256=saved['saveSha256'])


def wait_nes_label(label, seconds=20):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        ui.wait_activity(ui.NES,seconds=3)
        labels=' '.join(n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node'))
        if label in labels:return
        time.sleep(.25)
    raise RuntimeError('NES did not show '+label)


def verified_visible_journal(labels, rows):
    if not rows:raise ValueError('Cannot expect a result without verified real-game rows')
    latest=rows[-1]
    expected=(f"Журнал NES · подтверждённых ходов: {len(rows)}",
              f"Последний ход: {latest['button']} · кадр {latest['afterFrame']}",
              f"VOID LANCER · ИГРА · счёт {latest['gameAfter']['score']} · жизни {latest['gameAfter']['lives']}",
              'Записи не используются для обучения модели.')
    # Count and frame must end at a field boundary; 100 is not evidence for 10.
    if not any(all(re.search(re.escape(value)+r'(?![0-9])',label) for value in expected) for label in labels):
        raise ValueError('Journal UI did not show the actual current ROM count, last move and game state')
    return dict(confirmedMoves=len(rows),lastButton=latest['button'],lastFrame=latest['afterFrame'],
                score=latest['gameAfter']['score'],lives=latest['gameAfter']['lives'])


def verify_visible_journal(journal, model_sha, phase):
    rows=verified_generic_rows(journal,model_sha)
    ui.tap_text('Открыть дополнительные настройки',swipes=0)
    ui.tap_text('Состояние и опыт',swipes=0)
    deadline=time.monotonic()+15
    while time.monotonic()<deadline:
        ui.wait_activity(ui.NES,seconds=3)
        labels=[node.get('text','') for node in ET.fromstring(ui.dump_ui()).iter('node')]
        if any('Журнал NES · подтверждённых ходов:' in label for label in labels):break
        time.sleep(.25)
    else:raise RuntimeError('No verified result appeared in visible journal: '+phase)
    receipt=verified_visible_journal(labels,rows)
    ui.tap_text('Состояние и опыт',swipes=0)
    ui.tap_text('Скрыть дополнительные настройки',swipes=0)
    if private_file(GAME_LEDGER,LEDGER_LIMIT)!=journal:
        raise RuntimeError('Opening the historical journal changed the verified ledger')
    print('REAL_ROM_PUBLIC_JOURNAL_PASS '+json.dumps(dict(phase=phase,**receipt)),flush=True)
    return receipt


def observe_saved_void_lancer(rom_sha,machine):
    if rom_sha!=ROM_SHA:raise ValueError('Manual check cannot interpret another ROM')
    mem=machine['cpu']['mem']
    state,x,y,lives=(mem[i] for i in (0,6,7,10))
    if (any(type(i) is not int or i<0 or i>255 for i in (state,x,y,lives)) or state>3 or lives>9):
        raise ValueError('Invalid pinned VOID LANCER CPU observation')
    return dict(state=state,x=x,y=y,lives=lives)


def verified_manual_move(previous, saved, ack):
    epoch,key,start,end,digest=ack
    start,end=int(start),int(end)
    before,after=previous['gameAfter'],saved['observation']
    if (epoch!=previous['epoch'] or key not in ('LEFT','RIGHT') or
            not previous['afterFrame']<=start<end<=saved['frame'] or end-start<15 or int(digest)==0):
        raise ValueError('No matching completed manual permit in the current game epoch')
    if (saved['romSha256']!=ROM_SHA or str(saved['hash'] & 0xffffffff)==previous['afterHash'] or
            before['state']!=1 or after['state']!=1 or before['lives']!=after['lives'] or
            (after['x']>=before['x'] if key=='LEFT' else after['x']<=before['x'])):
        raise ValueError('Actual saved ship position did not confirm the requested direction')
    return dict(button=key,epoch=epoch,beforeFrame=start,afterFrame=end,afterHash=digest,
                beforeX=before['x'],afterX=after['x'],savedFrame=saved['frame'])


def verified_manual_checkpoint(saved, start_receipt):
    epoch,start,end,digest=start_receipt
    start,end=int(start),int(end)
    digest=int(digest)
    game=saved['observation']
    if (saved['romSha256']!=ROM_SHA or not epoch.isdigit() or
            not 0<=start<end<=saved['frame'] or end-start<15 or digest==0 or
            (saved['hash'] & 0xffffffff)==0 or game['state']!=1 or game['lives']<1):
        raise ValueError('Manual START did not produce a verified playing checkpoint')
    return dict(epoch=epoch,manualStartFrame=start,manualEndFrame=end,
                frame=saved['frame'],frameHash=str(saved['hash']&0xffffffff),
                lives=game['lives'],x=game['x'],y=game['y'],romSha256=ROM_SHA)


def verify_gameplay_checkpoint_entry(proof,row):
    if ((row['epoch'],row['beforeFrame'],row['beforeHash'])!=
            (proof['epoch'],proof['frame'],proof['frameHash']) or
            row['gameBefore']['state']!=1 or row['button']=='START'):
        raise ValueError('First model action did not consume the exact saved playing frame')


def start_game_manually_for_vision(pid,output,snapshot_file=None):
    require_model_controls_idle(pid)
    xml=ui.dump_ui()
    points=[ui.target_bounds(xml,label) for label in ('NES START button','Сохранить')]
    if any(point is None for point in points):raise RuntimeError('Missing visible START or Save')
    button,save=([str(value) for value in point] for point in points)
    prefix=('shell','logcat','--pid='+pid,'-d','-s','LocalPilotManual:I','*:S')

    def manual_start_receipts():
        return re.findall(r'epoch=(\d+) button=START before=(\d+) after=(\d+) hash=(\d+)',ui.adb(*prefix))

    if manual_start_receipts():raise RuntimeError('Expected no previous manual START')
    ui.adb('shell','input','swipe',*button,*button,'450')
    deadline=time.monotonic()+3
    while time.monotonic()<deadline:
        seen=manual_start_receipts()
        if seen:break
        time.sleep(.1)
    if len(seen)!=1:raise RuntimeError('Expected one completed visible START')
    ui.adb('shell','input','tap',*save)
    wait_nes_label('Прогресс сохранён · NES кадр')
    snapshots=[]
    saved=checkpoint(observe_machine=observe_saved_void_lancer,
                     observe_snapshot=snapshots.append if snapshot_file else None)
    proof=verified_manual_checkpoint(saved,seen[0])
    if snapshot_file:
        # Only the isolated pinned public ROM fixture; the runner removes the
        # CPU/PPU state after replay and uploads only timings and summarized results.
        snapshot_file.parent.mkdir(parents=True,exist_ok=True)
        snapshot_file.write_text(json.dumps(snapshots[0],separators=(',',':')))
    require_model_controls_idle(pid)
    (output.parent/'vision-playing-checkpoint.json').write_text(json.dumps(proof,indent=2)+'\n')
    print('VISION_MANUAL_GAMEPLAY_CHECKPOINT_PASS '+json.dumps(proof),flush=True)
    return proof


def verify_manual_after_stop(pid, previous, journal, old_inference, output):
    # Collect trusted control coordinates while frozen so UI dumping does not
    # consume the live game's timing window between handover and the real touch.
    key='LEFT' if previous['gameAfter']['x']>=120 else 'RIGHT'
    xml=ui.dump_ui()
    points=[ui.target_bounds(xml,label) for label in ('Ручное','NES '+key+' button','Сохранить')]
    if any(point is None for point in points):raise RuntimeError('Missing visible manual controls')
    ui.wait_activity(ui.NES,seconds=3)
    prefix=('shell','logcat','--pid='+pid,'-d','-s','LocalPilotManual:I','*:S')

    def manual_receipts():
        return re.findall(r'epoch=(\d+) button=(LEFT|RIGHT) before=(\d+) after=(\d+) hash=(\d+)',ui.adb(*prefix))

    old=manual_receipts()
    manual,button,save=([str(value) for value in point] for point in points)
    ui.adb('shell','input','tap',*manual)
    time.sleep(.25) # Allow JS to confirm STOP and release STEP_MODE.
    ui.adb('shell','input','swipe',*button,*button,'450')
    deadline=time.monotonic()+2
    while time.monotonic()<deadline:
        seen=manual_receipts()
        if seen[:len(old)]!=old or len(seen)>len(old)+1:
            raise RuntimeError('Unexpected extra or rewritten manual receipts')
        if len(seen)==len(old)+1:break
        time.sleep(.1)
    else:raise RuntimeError('No completed manual permit after the real direction button')
    ui.adb('shell','input','tap',*save)
    wait_nes_label('Прогресс сохранён · NES кадр')
    saved=checkpoint(observe_machine=observe_saved_void_lancer)
    if seen[-1][1]!=key:raise RuntimeError('Manual receipt is not the direction actually pressed')
    proof=verified_manual_move(previous,saved,seen[-1])
    if (ui.one_process()!=pid or private_file(GAME_LEDGER,LEDGER_LIMIT)!=journal or
            private_file(INFERENCE_LEDGER,LEDGER_LIMIT)!=old_inference):
        raise RuntimeError('Manual handover replaced the app process, or work by the model reappeared')
    proof.update(sameProcess=True,modelLedgerUnchanged=True)
    (output.parent/'real-game-manual.json').write_text(json.dumps(proof,indent=2)+'\n')
    print('REAL_ROM_MANUAL_AFTER_STOP_PASS '+json.dumps(proof),flush=True)
    return proof


def verify_pocket_resume(old_pid, previous, before, model_sha, output):
    """Public Save and Continue, across a full process restart, without auto-input."""
    ui.tap_text('Сохранить',swipes=0)
    wait_nes_label('Прогресс сохранён · NES кадр '+str(previous['afterFrame']))
    saved=checkpoint()
    if (saved['romSha256']!=ROM_SHA or saved['frame']!=previous['afterFrame'] or
            str(saved['hash'] & 0xffffffff)!=previous['afterHash']):
        raise RuntimeError('Public Save did not persist the last confirmed real-game frame')
    if private_file(GAME_LEDGER,LEDGER_LIMIT)!=before:
        raise RuntimeError('A stale move reached the ledger during Save')
    inference_before=private_file(INFERENCE_LEDGER,LEDGER_LIMIT)
    journal_before=verify_visible_journal(before,model_sha,'BEFORE_RESTART')
    ui.adb('shell','am','force-stop',PACKAGE)
    dead=subprocess.run(['adb','shell','pidof',PACKAGE],capture_output=True,timeout=10)
    if dead.returncode!=1 or dead.stdout.strip() or dead.stderr.strip():
        raise RuntimeError('Could not prove the old isolated app process ended')
    ui.adb('shell','am','start','-W','-n',PACKAGE+'/'+ui.MAIN)
    ui.wait_activity(ui.MAIN)
    ui.tap_text('Рабочее окно · игра и агент')
    ui.wait_activity(ui.NES)
    pid=ui.one_process()
    if pid==old_pid:raise RuntimeError('Continue did not cross a process restart')
    ui.tap_text('Игра',swipes=0)
    ui.tap_text('Продолжить сохранение',swipes=0)
    wait_nes_label('Сохранение загружено · кадр '+str(saved['frame']))
    restored_journal=verify_visible_journal(before,model_sha,'AFTER_RESTART')
    if restored_journal!=journal_before:raise RuntimeError('Restart changed the visible real-game history')
    if (private_file(GAME_LEDGER,LEDGER_LIMIT)!=before or
            private_file(INFERENCE_LEDGER,LEDGER_LIMIT)!=inference_before):
        raise RuntimeError('Restore ran a stale or automatic action without consent')
    ui.tap_text('Запустить выбранного агента NES',swipes=0)
    deadline=time.monotonic()+150
    while time.monotonic()<deadline:
        ui.wait_activity(ui.NES,seconds=3)
        updated=private_file(GAME_LEDGER,LEDGER_LIMIT)
        if not updated.startswith(before):raise RuntimeError('Resume rewrote existing game history')
        if len(updated)>len(before):break
        time.sleep(.4)
    else:raise RuntimeError('No verified model action after explicit Continue and Agent')
    ui.tap_text('STOP',swipes=0)
    wait_nes_label('освобождение JS-ввода подтверждено')
    if ui.one_process()!=pid:raise RuntimeError('App process changed during the resumed game')
    stable=private_file(GAME_LEDGER,LEDGER_LIMIT)
    if not stable.startswith(updated):raise RuntimeError('Resumed STOP rewrote game history')
    time.sleep(1)
    if private_file(GAME_LEDGER,LEDGER_LIMIT)!=stable:
        raise RuntimeError('Another real-game action completed after resumed STOP')
    new_rows=verified_generic_rows(stable[len(before):],model_sha)
    link=verified_resume_link(saved,previous,new_rows[0])
    if len(new_rows)>1:verified_feedback_links(new_rows)
    inference=private_file(INFERENCE_LEDGER,LEDGER_LIMIT)
    if not inference.startswith(inference_before):raise RuntimeError('Resume rewrote inference history')
    correlate_inference(inference[len(inference_before):],new_rows,model_sha)
    tool_log=ui.adb('shell','logcat','--pid='+pid,'-d','-s','LocalPilotTools:I','*:S')
    verified_tool_calls(tool_log,new_rows,model_sha)
    receipt=dict(**link,processRestarted=True,restoredWithoutAutoInput=True,
                 oldLedgerPreserved=True,confirmedResumedMoves=len(new_rows),stopLedgerUnchanged=True,
                 publicJournalRestored=restored_journal)
    (output.parent/'real-game-resume.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print('REAL_ROM_SAVE_RESUME_PASS '+json.dumps(receipt),flush=True)
    receipt['manualHandover']=verify_manual_after_stop(pid,new_rows[-1],stable,inference,output)
    return receipt


def verified_bound_model(labels, model_sha):
    expected=(f'Установлена: import:{model_sha[:16]}', f'SHA-256 {model_sha}',
              'BOUND: назначена NES', 'Инференс и пригодность к игре проверяются отдельно.')
    if not any(set(expected)<=set(text.splitlines()) for text in labels):
        raise ValueError('NES status did not show the exact bound model and full SHA-256')
    return dict(modelId='import:'+model_sha[:16],modelSha256=model_sha,bound=True)


def visible_model_binding(model_sha):
    ui.tap_text('Управление моделями NES',swipes=0)
    ui.tap_text('Статус выбранной модели',swipes=0)
    deadline=time.monotonic()+12
    while time.monotonic()<deadline:
        labels=[n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node')]
        if any('Установлена:' in text for text in labels):break
        time.sleep(.25)
    else:raise RuntimeError('No model identity shown by the NES status button')
    receipt=verified_bound_model(labels,model_sha)
    click_exact('Закрыть',package=PACKAGE,button=True)
    return receipt


def require_model_controls_idle(pid):
    ui.wait_activity(ui.NES,seconds=3)
    if ui.one_process()!=pid:raise RuntimeError('Model controls changed the NES process')
    files=ui.adb('shell','run-as',PACKAGE,'ls','files').splitlines()
    if any(path.rsplit('/',1)[1] in files for path in (GAME_LEDGER,INFERENCE_LEDGER)):
        raise RuntimeError('Model controls created gameplay or inference history before Agent')
    logs=ui.adb('shell','logcat','--pid='+pid,'-d','-s',
                'LocalPilotNative:I','LocalPilotTools:I','LocalPilotObservation:I','*:S')
    if any(tag in logs for tag in ('phase=model_prepare','controller_sampler=','chosen=','profile=GAME_RAM','profile=GAME_PIXELS')):
        raise RuntimeError('Model controls initiated game observation or inference before Agent')


def verify_pocket_model_controls(pid, model_sha, filename, output):
    before=visible_model_binding(model_sha)
    ui.tap_text('Управление моделями NES',swipes=0)
    ui.tap_text('Проверить SHA-256 файлов',swipes=0)
    result=wait_library_result('HASH_VERIFIED',output,'pocket-visible-file-verify')
    if f'HASH_VERIFIED · SHA-256 {model_sha} · это проверка файлов, инференс ещё не проверен' not in result:
        raise RuntimeError('File verification did not show the exact digest and separate inference status')
    ui.tap_text('Управление моделями NES',swipes=0)
    ui.tap_text('Импорт GGUF',swipes=0)
    wrong_sha=('0' if model_sha[0]!='0' else '1')+model_sha[1:]
    ui.enter_verified_sha256(wrong_sha,'Импорт GGUF')
    click_exact('Выбрать файл',package=PACKAGE,button=True)
    picker_select_fixture(filename)
    wait_nes_label('Операция отклонена: не прошла проверка SHA-256',seconds=60)
    click_exact('Закрыть',package=PACKAGE,button=True)
    if visible_model_binding(model_sha)!=before:
        raise RuntimeError('Rejected GGUF changed the previously bound model')
    require_model_controls_idle(pid)
    receipt=dict(**before,wrongDigestRejected=True,previousBindingPreserved=True,
                 noInferenceBeforeAgent=True,modelFileHashVerified=True)
    (output.parent/'real-game-model-controls.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print('REAL_ROM_MODEL_CONTROLS_PASS '+json.dumps(receipt),flush=True)
    return receipt


def verify(apk,directory,output,attempt=None,entry="model-from-title",snapshot_file=None):
    if attempt is None:attempt={}
    if not ui.is_emulator():raise RuntimeError('Isolated Android emulator required')
    output.parent.mkdir(parents=True,exist_ok=True)
    for name in FILES:
        size,digest=FILES[name]
        path=directory/name
        if path.stat().st_size!=size or hashlib.sha256(path.read_bytes()).hexdigest()!=digest:raise RuntimeError('Local model identity mismatch')
    if hashlib.sha256((directory/ROM).read_bytes()).hexdigest()!=ROM_SHA:raise RuntimeError('Local real ROM identity mismatch')
    with zipfile.ZipFile(apk) as z:source=json.loads(z.read('assets/localpilot-source.json'))['sourceSha']
    api=int(ui.adb('shell','getprop','ro.build.version.sdk'))
    abi=ui.adb('shell','getprop','ro.product.cpu.abi').strip()
    if api!=35 or abi!='x86_64':raise RuntimeError('Actual real-game test device does not match API35 x86_64')
    attempt.update(modelProfile=MODEL_PROFILE,modelRepository=REPO,modelRevision=REVISION,sourceSha=source,apkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                   modelSha256=FILES[MODEL][1],romSha256=ROM_SHA,androidApi=api,abi=abi,
                   evidenceType='EMULATOR_ANDROID',physicalDevice=False)
    vision=MODEL_PROFILE=='lfmvl450'
    if vision:attempt['projectorSha256']=FILES[PROJECTOR][1]
    attempt['entry']=entry
    (output.parent/'attempt-identity.json').write_text(json.dumps(attempt,indent=2)+'\n')
    command('adb','install',str(apk),timeout=120)
    ui.adb('shell','am','start','-W','-n',PACKAGE+'/'+ui.MAIN);ui.wait_activity(ui.MAIN)
    main_ui='\n'.join(n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node'))
    if 'новый рисунок' in main_ui or 'Награда не установлена; веса GGUF не обучались' in main_ui:
        raise RuntimeError('Primary screen exposes historical fixture measurements')
    ui.tap_text('Рабочее окно · игра и агент');ui.wait_activity(ui.NES)
    app_pid=ui.one_process()
    public_ui='\n'.join(n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node'))
    if 'Учить Student' in public_ui or 'Внутренняя приёмка' in public_ui or 'Учебный ROM' in public_ui:
        raise RuntimeError('User workspace exposes educational controls or measurements')
    if ui.target_bounds(ui.dump_ui(),'Ручное') is None:raise RuntimeError('Manual control handover is missing')
    model_fixture_name='LOCALPILOT_CI_ONLY_GAME_MODEL.gguf'
    import_picker_file(directory/MODEL,FILES[MODEL][1],model_fixture_name,output)
    if vision:
        import_picker_file(directory/PROJECTOR,FILES[PROJECTOR][1],
                           'LOCALPILOT_CI_ONLY_GAME_MMPROJ.gguf',output,projector=True)
    ui.tap_text('Управление моделями NES',swipes=0);ui.tap_text('Привязать выбранный GGUF к NES',swipes=0)
    model_controls=verify_pocket_model_controls(app_pid,FILES[MODEL][1],model_fixture_name,output) if MODEL_PROFILE=='pocket' else None
    ui.tap_text('Управление моделями NES',swipes=0);ui.tap_text('Бюджет GGUF:',swipes=0)
    click_exact('16 действий',package=PACKAGE)
    if MODEL_PROFILE=='pocket':
        ui.tap_text('Сохранить',swipes=0)
        wait_nes_label('Нет запущенной игры. Открой .nes')
        ui.tap_text('Игра',swipes=0)
        ui.tap_text('Продолжить сохранение',swipes=0)
        wait_nes_label('Нет сохранённой игры. Запусти игру')
        print('REAL_ROM_EMPTY_SAVE_CONTROLS_PASS',flush=True)
    command('adb','push',str(directory/ROM),'/sdcard/Download/LOCALPILOT_CI_ONLY_VOIDLANCER.nes',timeout=60)
    ui.tap_text('Игра',swipes=0);ui.tap_text('Открыть .nes',swipes=0)
    picker_select_fixture('LOCALPILOT_CI_ONLY_VOIDLANCER.nes');ui.wait_activity(ui.NES)
    if MODEL_PROFILE=='pocket':require_model_controls_idle(app_pid)
    if entry=='manual-checkpoint' and not vision:raise RuntimeError('Manual checkpoint is reserved for vision diagnosis')
    if snapshot_file and entry!='manual-checkpoint':raise RuntimeError('No snapshot export outside isolated vision check')
    gameplay_checkpoint=start_game_manually_for_vision(app_pid,output,snapshot_file) if entry=='manual-checkpoint' else None
    ui.tap_text('Запустить выбранного агента NES',swipes=0)
    deadline=time.monotonic()+16*120+45;rows=[]
    while time.monotonic()<deadline:
        if PACKAGE+'/'+ui.NES not in ui.resumed_activity():raise RuntimeError('Vision agent left actual game screen')
        try:
            raw=private_file('files/console-ai-user-rom-v1.log',262144)
            rows=verified_generic_rows(raw,FILES[MODEL][1])
            if gameplay_checkpoint and rows:verify_gameplay_checkpoint_entry(gameplay_checkpoint,rows[0])
            (output.parent/'real-game-transitions.log').write_bytes(raw)
            inference=private_file('files/harness-model-execution-v1.log',262144)
            calls=correlate_inference(inference,rows,FILES[MODEL][1])
            (output.parent/'real-game-inference.log').write_bytes(inference)
            (output.parent/'partial-game-observation.json').write_text(json.dumps(dict(result='PARTIAL_NOT_ACCEPTED',observed=rows),indent=2)+'\n')
            progress=any(verified_game_progress(r) for r in rows)
            if rows and rows[-1]['gameAfter']['state']==2:
                raise RuntimeError('Actual VOID LANCER GAME OVER before accepted gameplay; preserved real observations')
            if len(rows)>=4 and progress:
                feedback=verified_feedback_links(rows)
                break
        except EvidencePending:pass
        text='\n'.join(n.get('text','') for n in ET.fromstring(ui.dump_ui()).iter('node'))
        if 'STOP:' in text:raise RuntimeError('Real game agent stopped before verified game progress: '+text[:800])
        if len(rows)>=16:raise RuntimeError('No real score/kill progress within the selected game episode')
        time.sleep(.5)
    else:raise RuntimeError('Real game did not confirm model-driven score/kill progress')
    started_by_model=any(row['button']=='START' and row['gameBefore']['state']==0 and row['gameAfter']['state']==1 for row in rows)
    if not gameplay_checkpoint and not started_by_model:raise RuntimeError('Real game did not start through a correlated model START')
    if not any(row['semanticControl'] and row['gameBefore']['state']==1 and row['gameAfter']['state']==1 for row in rows):
        raise RuntimeError('Frames changed but ship movement, firing or bomb use was not confirmed')
    inflight_stop=None
    if MODEL_PROFILE=='pocket':
        inflight_stop=verify_pocket_inflight_stop(app_pid,rows,raw,output)
    else:
        ui.tap_text('STOP',swipes=0)
        before=private_file('files/console-ai-user-rom-v1.log',262144);time.sleep(1)
        if before!=private_file('files/console-ai-user-rom-v1.log',262144):raise RuntimeError('Action completed after real-game STOP')
    native_settings=ui.adb('shell','logcat','-d','-s','LocalPilotNative:I','*:S')
    native_sampling=verified_controller_settings(native_settings,MODEL_PROFILE,len(rows))
    tool_log=ui.adb('shell','logcat','-d','-s','LocalPilotTools:I','*:S')
    tool_calls=verified_tool_calls(tool_log,rows,FILES[MODEL][1])
    pixel_timings=None
    if vision:
        observations=ui.adb('shell','logcat','-d','-s','LocalPilotObservation:I','*:S')
        pixel_timings=verify_game_pixels(observations,native_settings,rows)
        (output.parent/'vision-prefill-evidence.log').write_text(observations+'\n'+native_settings)
    (output.parent/'model-tool-invocations.log').write_text(tool_log)
    (output.parent/'native-controller-settings.log').write_text('\n'.join(line for line in native_settings.splitlines() if 'controller_sampler=' in line)+'\n')
    resume=verify_pocket_resume(app_pid,rows[-1],raw,FILES[MODEL][1],output) if MODEL_PROFILE=='pocket' else None
    report=dict(result='REAL_ROM_GGUF_GAME_PROGRESS_PASS',modelProfile=MODEL_PROFILE,modelRepository=REPO,modelRevision=REVISION,sourceSha=source,
                apkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(),romSha256=ROM_SHA,
                modelSha256=FILES[MODEL][1],modelKind='VISION_GGUF_WITH_NES_RGB_AND_PHASE_GUARD' if vision else 'TEXT_GGUF_WITH_VERIFIED_GAME_RAM',
                projectorSha256=FILES[PROJECTOR][1] if vision else None,visionPrefillMs=pixel_timings,
                transitions=rows,inferenceCallsForModel=calls,nativeSamplingStarted=native_sampling,modelToolCalls=tool_calls,exactModelActionAndFrameMatch=True,semanticGameControlVerified=True,
                realScoreBefore=rows[0]['gameBefore']['score'],realScoreAfter=rows[-1]['gameAfter']['score'],
                gameProgressVerified=True,feedbackLinks=feedback,sameSessionFeedbackVerified=True,
                inFlightStop=inflight_stop,saveResume=resume,modelControls=model_controls,
                modelTransport='VISIBLE_SAF',romTransport='VISIBLE_SAF',decisionInput='NES_RGB_WITH_PHASE_GUARD' if vision else 'VERIFIED_ROM_RAM',visionInferencePerformed=vision,
                currentRomPreserved=True,gameStartedByModel=started_by_model,manualGameplayCheckpoint=gameplay_checkpoint,educationalScene=False,reward=None,
                gameVictory=rows[-1]['gameAfter']['state']==3,physicalDevice=False,releaseReady=False)
    output.write_text(json.dumps(report,indent=2)+'\n');print('REAL_ROM_GGUF_GAME_PROGRESS_PASS '+json.dumps(report))

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('mode',choices=['prepare','verify'])
    p.add_argument('--directory',type=Path,default=Path('build/real-nes-vision'))
    p.add_argument('--apk',type=Path);p.add_argument('--output',type=Path,default=Path('real-nes-evidence/report.json'))
    p.add_argument('--model-profile',choices=sorted(MODEL_PROFILES),default='qwen35')
    p.add_argument('--entry',choices=['model-from-title','manual-checkpoint'],default='model-from-title')
    p.add_argument('--host-replay-snapshot',type=Path)
    a=p.parse_args()
    select_model(a.model_profile)
    if a.mode=='prepare':prepare(a.directory)
    else:
        attempt={}
        try:verify(a.apk,a.directory,a.output,attempt,a.entry,a.host_replay_snapshot)
        except Exception as error:
            a.output.parent.mkdir(parents=True,exist_ok=True)
            a.output.write_text(json.dumps(dict(result='FAIL',error=str(error)[:1800],attemptIdentity=attempt,educationalScene=False if attempt.get('romSha256')==ROM_SHA else None,releaseReady=False))+'\n')
            partial=a.output.parent/'partial-game-observation.json'
            if partial.is_file():print('ACTUAL_GAME_FAILURE_DIAGNOSTIC '+partial.read_text()[:24000],flush=True)
            if ui.is_emulator():
                # This isolated run contains only the pinned public CI ROM/model.
                # Capture the native call even when no game transition completed.
                try:
                    inference=private_file('files/harness-model-execution-v1.log',262144)
                    (a.output.parent/'real-game-inference.log').write_bytes(inference)
                    print('ACTUAL_GAME_INFERENCE_DIAGNOSTIC '+inference.decode()[-12000:],flush=True)
                except EvidencePending:pass
                timing=ui.adb('shell','logcat','-d','-s','LocalPilotNative:I','LocalPilotObservation:I','LocalPilotTools:I','*:S')[-16000:]
                (a.output.parent/'native-phase-timings.log').write_text(timing)
                print('ACTUAL_NATIVE_PHASE_TIMINGS '+timing,flush=True)
                ui.write_failure_diagnostics(a.output,error)
            raise
