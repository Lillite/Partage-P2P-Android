"""DC admission, timeout and an opt-in live check for the reported hub."""
from contextlib import closing
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import time
from uuid import uuid4

from hub_room import Peer


def silent_hub(root, family, ip):
    with socket.socket(family) as server:
        server.bind((ip,0))
        server.listen()
        server.settimeout(8)
        client=Peer(root, 'silent'+str(family))
        try:
            client.send('open', network='dc', address=f'adc://test.invalid:{server.getsockname()[1]}',
                        nick='PartageTest', hubIPs=[ip])
            with closing(server.accept()[0]) as conn:
                conn.settimeout(5)
                assert conn.recv(512).startswith(b'HSUP')
                start=time.monotonic()
                result=client.wait('disconnected')
                assert time.monotonic()-start < 22, result
                assert '15 secondes' in result['detail'] or 'timeout' in result['detail'],result
        finally:client.close()


def probe(root):
    host='uhub.mimic.cz'
    try:
        ips=list(dict.fromkeys(r[4][0] for r in socket.getaddrinfo(host,1515,type=socket.SOCK_STREAM)))
        print('DNS du runner :', ', '.join(ips),flush=True)
    except OSError as e:
        print('DNS indisponible :',e,flush=True)
        return
    cmd=dict(op='open',network='dc',address='adc://uhub.mimic.cz:1515',
             nick='Partage'+uuid4().hex[:6],hubIPs=ips)
    proc=subprocess.Popen([os.environ['WORKER'],str(root)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
    started=time.monotonic()
    compare=os.environ.get('DC_COMPARE_ACTIVE')=='1'
    limit=threading.Timer(80 if compare else 135,proc.terminate)
    limit.start()
    try:
        proc.stdin.write(json.dumps(cmd)+'\n');proc.stdin.flush()
        joined=False; seen=False; requested=False
        active={}
        fallback=None
        target=os.environ.get('DC_LIST_PEER','')
        for line in proc.stdout:
            if not line.startswith('{'):continue
            event=json.loads(line)
            if event['type'] in ('phase','connected','disconnected','error'):
                print(event['type'],event.get('detail',''),flush=True)
            if event['type']=='connected':joined=True
            peer=event.get('peer','')
            if event['type']=='member' and event.get('mode')=='Actif' and event.get('size',0)>0 and event.get('role')!='Bot':
                active[peer]=event['size']
            if event['type']=='left':active.pop(peer,None)
            if target and event['type']=='member' and peer==target:
                if not seen:print('Membre trouvé ; mode annoncé :', event.get('mode','inconnu'), 'octets partagés :',event.get('size',0),flush=True)
                seen=True
            if target and seen and joined and not requested:
                requested=True
                proc.stdin.write(json.dumps(dict(op='browse',peer=target,folder='/'))+'\n');proc.stdin.flush()
            if event['type']=='folder':
                print('Liste reçue de',peer,'; entrées à la racine :',event.get('total',0),flush=True)
                if compare:break
            if event['type']=='listfail':
                print('Échec de la liste :',event.get('detail',''),flush=True)
                if compare and not fallback:
                    choices=sorted((n for n in active if n!=target),key=active.get)
                    print('Autres membres actifs avec partage annoncé :',len(choices),flush=True)
                    if not choices:break
                    fallback=choices[0]
                    proc.stdin.write(json.dumps(dict(op='browse',peer=fallback,folder='/'))+'\n');proc.stdin.flush()
                elif compare:break
            if event['type'] in ('disconnected','error'):break
        print('Membre observé :',seen,'; durée de la session :',round(time.monotonic()-started),'s ; code processus :',proc.poll(),flush=True)

    finally:
        limit.cancel();proc.terminate();proc.wait(timeout=5)


if __name__=='__main__':
    with tempfile.TemporaryDirectory() as work:
        root=Path(work)
        if '--mimic' in sys.argv:probe(root)
        else:
            from concurrent.futures import ThreadPoolExecutor
            with ThreadPoolExecutor(2) as pool:
                tasks=[pool.submit(silent_hub,root,f,ip) for f,ip in [(socket.AF_INET,'127.0.0.1'),(socket.AF_INET6,'::1')]]
                for task in tasks:task.result()
            print('IPv4 et IPv6 : négociation muette terminée dans le délai prévu.')
