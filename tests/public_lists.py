"""Opt-in public diagnostics. Request directory metadata only. Never log file names."""
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import time
from uuid import uuid4


def desktop(root, address, nick):
    session='dcref'
    def tmux(*args, output=False):
        result=subprocess.run(['tmux',*args],check=True,capture_output=True,text=True)
        return result.stdout if output else ''
    def command(value):
        tmux('send-keys','-t',session,'-l',value)
        tmux('send-keys','-t',session,'Enter')
    tmux('new-session','-d','-x','150','-y','36','-s',session,'ncdc','-c',str(root))
    try:
        time.sleep(3)
        command('/set nick ListCheck'+uuid4().hex[:6])
        command('/open mimic '+address)
        time.sleep(8)
        command('/browse '+nick)
        time.sleep(32)
        screen=tmux('capture-pane','-t',session,'-p',output=True)
        for line in screen.splitlines():
            if any(k in line.lower() for k in ('download','register','guest','share','invalid','error','minimum','password','offline','not found','not online','connecting','logged in','connected','encrypted','tls','secure','restrict','version','slot','unknown')):
                print('NCDC',line.strip()[:360],flush=True)
        total=sum(f.stat().st_size for f in (root/'fl').glob('*') if f.is_file())
        print('NCDC cached list bytes',total,flush=True)
    finally:
        subprocess.run(['tmux','kill-session','-t',session],check=False,capture_output=True)


def mobile(root,address,target=None,limit=2,auto=False):
    root.mkdir()
    proc=subprocess.Popen([os.environ['WORKER'],str(root)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
    timer=threading.Timer(155,proc.terminate);timer.start()
    start=None
    active={}; attempted=[];current=None;joined=False
    def send(**v):
        proc.stdin.write(json.dumps(v)+'\n');proc.stdin.flush()
    try:
        send(op='open',network='dc',address=address,nick='ListCheck'+uuid4().hex[:6])
        for line in proc.stdout:
            if not line.startswith('{'):continue
            ev=json.loads(line);kind=ev['type'];peer=ev.get('peer','')
            if kind=='member':
                if peer==target:print('MOBILE target',peer,ev.get('mode'),ev.get('size'),flush=True)
                if ev.get('mode') in ('Actif','') and ev.get('size',0)>0 and ev.get('role')!='Bot':active[peer]=ev['size']
            if kind=='left':active.pop(peer,None)
            if kind in ('hubinfo','connected','disconnected','error','listfail','hubstatus'):
                print('MOBILE',address,kind,ev.get('detail','')[:360],flush=True)
            if kind in ('chat','private') and (peer in ('Hub','MiMicMod','Security','Hub-Security') or any(k in ev.get('detail','').lower() for k in ('register','minimum','restricted','not allowed','access denied','not permitted','too small','guest','download rights'))):
                print('HUB NOTICE',ev.get('detail','')[:700],flush=True)
            if kind=='connected':
                joined=True
                if auto:
                    start=threading.Timer(4,lambda:send(op='browse',peer=target,folder='/') if target else send(op='findlist'))
                    start.start()
            if kind in ('finding','findend'):
                print('MOBILE',address,kind,ev.get('detail',''),flush=True)
                if kind=='findend' and ev.get('detail'):break
            if kind in ('disconnected','error'):break
            if kind=='folder':
                print('RECEIVED',address,peer,ev.get('total',0),'root entries',flush=True)
                break
            if kind=='listfail':
                current=None
                if auto and target and not attempted:
                    attempted.append(target)
                    send(op='findlist',peer=target)
            if joined and current is None and not auto:
                if target and not attempted and target in active:current=target
                elif len(attempted)<limit:
                    current=next((x for x in sorted(active,key=active.get) if x not in attempted),None)
                else:break
                if current is not None:
                    print('REQUEST',address,current,flush=True)
                    attempted.append(current);send(op='browse',peer=current,folder='/')
    finally:
        if start:start.cancel()
        timer.cancel();proc.terminate();proc.wait(timeout=6)


if __name__=='__main__':
    with tempfile.TemporaryDirectory() as w:
        root=Path(w)
        addr='adc://uhub.mimic.cz:1515'
        # Sequential logins allow the hub to enforce its connection policy.
        if os.environ.get('DC_FIND_LISTS'):
            hubs=[addr,'adc://lanparty.cc:1511','dchub://metalfans.klfree.net:411']
            if os.environ.get('DC_NMDC_ONLY')=='1':
                hubs=['dchub://houbalesni.mujsrv.cz:4111','dchub://international.dchub.net:411']
            with ThreadPoolExecutor(max_workers=3) as pool:
                jobs=[pool.submit(mobile,root/str(i),hub,'FLus239' if hub==addr else None,auto=True) for i,hub in enumerate(hubs)]
                for job in jobs:job.result()
            raise SystemExit(0)
        if os.environ.get('DC_OTHER_LISTS'):
            with ThreadPoolExecutor(max_workers=2) as pool:
                jobs=[pool.submit(mobile,root/'mimic',addr,None,4),pool.submit(mobile,root/'other','dchub://houbalesni.mujsrv.cz:4111',None,4)]
                for job in jobs:job.result()
            raise SystemExit(0)
        mobile(root/'mimic',addr,'FLus239',1)
        desktop(root/'ncdc',addr,'FLus239')
        mobile(root/'reference','adc://dc.blicky.net:2780',limit=2)
