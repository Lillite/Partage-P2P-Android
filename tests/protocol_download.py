"""Feed the actual signed-release worker through its public command interface."""
import os,subprocess,pathlib,tempfile,queue,threading,socket,json,time,sys,struct,hashlib,base64,contextlib
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import urllib.parse
# WORKER is the compiled app worker. WORKER_PREFIX can pass a JSON list of emulator arguments.
q=json.loads(os.environ.get("WORKER_PREFIX","[]"))
worker=os.environ["WORKER"]
testdir=pathlib.Path(tempfile.mkdtemp(prefix='partage-peers-'));filedir=testdir/'shared';filedir.mkdir();recv=testdir/'received';recv.mkdir()
(testdir/'offer').mkdir()
name='partage-temoin.bin';data=(b'Transfert de pair local sur le protocole.\n'*32768);(filedir/name).write_bytes(data);sh=hashlib.sha1(data).digest()
def port():
 with socket.socket() as s:s.bind(('127.0.0.1',0));return s.getsockname()[1]
class Worker:
 def __init__(self):
  self.p=subprocess.Popen(q+[worker,str(recv)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=open(testdir/'arm.log','ab'),text=True,bufsize=1);self.q=queue.Queue()
  def read():
   for l in self.p.stdout:
    if l.startswith('{'):self.q.put(json.loads(l))
   self.q.put({'type':'eof'})
  threading.Thread(target=read,daemon=True).start()
 def send(self,op,**kw):
  self.p.stdin.write(json.dumps({**kw,'op':op})+'\n');self.p.stdin.flush()
 def wait(self,kind,tm=20):
  end=time.monotonic()+tm
  while time.monotonic()<end:
   e=self.q.get(timeout=max(.01,end-time.monotonic()))
   if e['type']==kind:return e
   if e['type'] in ('eof','error'):raise RuntimeError(e)
  raise TimeoutError(kind)
 def close(self):
  if self.p.poll() is None:self.p.terminate()
 def transfer(self,kind,addr):
  self.send('open',network=kind,address=addr,nick='TelephoneTest',password='local-test-only',share=str(testdir/'offer') if kind=='dc' else '');self.wait('connected',18)
  self.send('search',query='partage-temoin');h=self.wait('hit',25);assert h['name']==name,h
  self.send('get',id=h['id']);f=self.wait('file',35);assert pathlib.Path(f['path']).read_bytes()==data
  print('OK',kind,len(data),'octets comparés, réception dans le moteur testé.',flush=True)
def dc(scheme='adc',external=None):
 hub=None;seeder=None;x=None
 try:
  hp=port();url=external or f'{scheme}://127.0.0.1:{hp}'
  if not external:
   conf=testdir/'uhub.conf';acl=testdir/'acl';acl.touch();plugins=testdir/'plugins';plugins.touch()
   conf.write_text(f'server_port={hp}\nserver_bind_addr=127.0.0.1\nfile_acl={acl}\nfile_plugins={plugins}\nhub_name=Local\n')
   hub=subprocess.Popen([os.environ.get("UHUB","uhub"),'-c',str(conf)],stdout=open(testdir/'hub.log','w'),stderr=subprocess.STDOUT);time.sleep(.4);assert hub.poll() is None,(testdir/'hub.log').read_text()
  seeder=subprocess.Popen([os.environ["DC_TEST_SOURCE"],url,str(filedir)],stdout=open(testdir/'seeder.log','w'),stderr=subprocess.STDOUT)
  for _ in range(120):
   if 'hub' in (testdir/'seeder.log').read_text().lower() and ('client' in (testdir/'seeder.log').read_text().lower() or 'connected' in (testdir/'seeder.log').read_text().lower()):break
   if seeder.poll() is not None:raise RuntimeError((testdir/'seeder.log').read_text()[-900:])
   time.sleep(.1)
  time.sleep(1);x=Worker();x.transfer('dc',url)
 finally:
  if x:x.close()
  if seeder:seeder.terminate();seeder.wait()
  if hub:hub.terminate();hub.wait()
class PeerHTTP(BaseHTTPRequestHandler):
 def do_GET(self):
  assert (self.path.startswith('/get/19/') or self.path.startswith('/uri-res/N2R?urn:sha1:')),self.path
  self.send_response(200);self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
 def log_message(self,*a):pass
def pack(n,raw=b'',children=()):
 b=b''.join(children)+(b'\0' if children and raw else b'')+raw;length=(len(b).bit_length()+7)//8;return bytes([(length<<6)|((len(n)-1)<<3)|(4 if children else 0)])+len(b).to_bytes(length,'little')+n.encode()+b
def gn(kind):
 http=ThreadingHTTPServer(('127.0.0.1',0),PeerHTTP);threading.Thread(target=http.serve_forever,daemon=True).start()
 listen=socket.socket();listen.bind(('127.0.0.1',0));listen.listen();hp=listen.getsockname()[1]
 def responder():
  with listen.accept()[0] as c:
   r=c.makefile('rb')
   def headers():
    while r.readline().strip():pass
   headers();c.sendall(b'GNUTELLA/0.6 200 OK\r\n'+(b'Content-Type: application/x-gnutella2\r\n' if kind=='g2' else b'')+b'\r\n');headers()
   if kind=='g1':
    h=r.read(23);n=int.from_bytes(h[19:],'little');pkt=r.read(n);assert h[16]==128 and b'partage-temoin' in pkt
    hit=b'\1'+struct.pack('<H',http.server_port)+socket.inet_aton('127.0.0.1')+struct.pack('<III',950,19,len(data))+name.encode()+b'\0urn:sha1:'+base64.b32encode(sh)+b'\0'+os.urandom(16)
    c.sendall(h[:16]+b'\x81\x01\x00'+struct.pack('<I',len(hit))+hit)
   else:
    while True:
     control=r.read(1)[0];length=int.from_bytes(r.read(control>>6),'little');n=r.read(((control>>3)&7)+1);body=r.read(length)
     if n==b'Q2':break
    assert b'partage-temoin' in body
    hit=pack('H',children=[pack('DN',name.encode()),pack('SZ',struct.pack('<Q',len(data))),pack('URN',b'sha1\0'+sh)])
    c.sendall(pack('QH2',b'\0'+body[-16:],[pack('NA',socket.inet_aton('127.0.0.1')+struct.pack('<H',http.server_port)),hit]))
   r.read(1)
 threading.Thread(target=responder,daemon=True).start();x=Worker()
 try:x.transfer(kind,f'127.0.0.1:{hp}')
 finally:x.close();listen.close();http.shutdown()
if __name__=='__main__':
 print('tests',testdir,flush=True)
 for k in sys.argv[1:] or ['g1','g2']:
  if k.startswith('nmdc://'):dc('nmdc',k)
  elif k=='dc':dc()
  else:gn(k)
