"""Interoperate through a real local ADC/NMDC hub with two independent client sessions."""
import json
import os
from pathlib import Path
import queue
import socket
import subprocess
import tempfile
import threading
import time

class Peer:
    def __init__(self, base, name):
        self.base = base / name
        self.base.mkdir()
        self.log = (base / (name + '.log')).open('wb')
        self.p = subprocess.Popen([os.environ['WORKER'], str(self.base)], text=True,
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log)
        self.events = queue.Queue()
        self.pending = []
        def read():
            for line in self.p.stdout:
                if line.startswith('{'): self.events.put(json.loads(line))
            self.events.put({'type':'eof'})
        threading.Thread(target=read, daemon=True).start()

    def send(self, op, **params):
        self.p.stdin.write(json.dumps(dict(op=op, **params))+'\n')
        self.p.stdin.flush()

    def wait(self, event_type, **attributes):
        def match(e):
            return e['type']==event_type and all(e.get(k)==v for k,v in attributes.items())
        deadline=time.monotonic()+40
        for i,e in enumerate(self.pending):
            if match(e):return self.pending.pop(i)
        while time.monotonic()<deadline:
            try:e=self.events.get(timeout=max(.01,deadline-time.monotonic()))
            except queue.Empty:break
            if match(e):return e
            if e['type'] in ('eof','error','listfail'):raise AssertionError(e)
            self.pending.append(e)
        raise AssertionError((event_type,attributes,self.pending[-12:]))

    def close(self):
        self.p.terminate()
        try:self.p.wait(4)
        except subprocess.TimeoutExpired:self.p.kill();self.p.wait()
        self.log.close()

def scenario(base,scheme,port):
    source=Peer(base, 'Source'); phone=Peer(base, 'Telephone')
    library=base/'share'; (library/'Cinema').mkdir(parents=True)
    data=b'Partage DC mobile\n'*65536; (library/'Cinema'/'temoin-video.bin').write_bytes(data)
    for i in range(84):(library/'Cinema'/f'extrait-{i:02}.txt').write_text('test')
    address=f'{scheme}://127.0.0.1:{port}'
    try:
        source.send('open',network='dc',address=address,nick='Archiviste',publicIP='127.0.0.1',port=43550,share=str(library))
        source.wait('connected')
        phone.send('open',network='dc',address=f'{scheme}://test.invalid:{port}',nick='Telephone',hubIPs=['::1','127.0.0.1'])
        phone.wait('connected')
        phone.wait('hubinfo',name='name')
        phone.wait('member',peer='Archiviste')
        source.wait('member',peer='Telephone')
        phone.send('say',message='Bonjour depuis le salon')
        source.wait('chat',peer='Telephone',detail='Bonjour depuis le salon')
        source.send('pm',peer='Telephone',message='Message prive de test')
        phone.wait('private',peer='Archiviste',detail='Message prive de test')
        phone.send('findlist')
        phone.wait('finding',peer='Archiviste')
        root=phone.wait('folder',path='/')
        assert any(e.get('dir') and e['name']=='Partage' for e in root['rows'])
        phone.send('browse',peer='Archiviste',folder='/Partage')
        assert phone.wait('folder',path='/Partage')['rows'][0]['name']=='Cinema'
        folder='/Partage/Cinema'
        phone.send('browse',peer='Archiviste',folder=folder)
        first=phone.wait('folder',path=folder);assert first['total']==85 and len(first['rows'])==80
        phone.send('browse',peer='Archiviste',folder=folder,offset=80)
        second=phone.wait('folder',path=folder,offset=80)
        file=next(f for f in second['rows'] if f['name']=='temoin-video.bin')
        phone.send('getlisted',peer='Archiviste',folder=folder,name=file['name'],id=file['hash'])
        received=phone.wait('file');assert Path(received['path']).read_bytes()==data
        phone.send('search',query='temoin-video')
        phone.wait('hit',name='temoin-video.bin')
        source.close()
        phone.wait('left',peer='Archiviste')
        print(scheme.upper(), 'OK : membres, salon, privé, dossiers, pagination, téléchargement et recherche',flush=True)
    finally:
        if source.p.poll() is None:source.close()
        phone.close()

if __name__=='__main__':
    with tempfile.TemporaryDirectory() as work:
        base=Path(work);port=43951
        subprocess.run(['go-hub','init'],cwd=base,check=True,stdin=subprocess.DEVNULL)
        with (base/'hub.log').open('wb') as log:
            hub=subprocess.Popen(['go-hub','serve','--host','127.0.0.1','--port',str(port)],cwd=base,stdout=log,stderr=log)
            try:
                for _ in range(60):
                    try:
                        with socket.create_connection(('127.0.0.1',port),.15):break
                    except OSError:time.sleep(.12)
                for scheme in ('adc','nmdc'):
                    directory=base/scheme;directory.mkdir();scenario(directory,scheme,port)
            finally:hub.terminate();hub.wait(timeout=8)
