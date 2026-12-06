"""Run a Nova search and download_torrent in the same bundled runtime as the APK."""
import base64
import hashlib
import json
import mimetypes
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer

runtime=Path(__file__).resolve().parents[1]/'.work/android/app/src/main/assets/python'
torrent=b'd4:infod6:lengthi1e4:name1:x12:piece lengthi16384e6:pieces20:'+hashlib.sha1(b'x').digest()+b'ee'
script="""from bs4 import BeautifulSoup
import requests
from helpers import download_file
from novaprinter import prettyPrinter
class temoin:
    def search(self, what, cat="all"):
        from urllib.parse import unquote
        assert unquote(what)=="deux mots"
        response=requests.get("https://source.example/search?q="+what)
        title=BeautifulSoup(response.text,"html.parser").select_one("h2").get_text()
        prettyPrinter({"name":title,"link":"https://source.example/get","size":"42 B"})
    def download_torrent(self,url):
        print(download_file(url))
"""
class Broker(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def respond(self,body,mime):
        self.send_response(200)
        for key,value in [('Content-Type',mime),('Content-Length',str(len(body))),('Cache-Control','no-store'),
            ('Content-Security-Policy',"default-src 'none'; script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval'; connect-src 'self'; worker-src 'self' blob:")]:self.send_header(key,value)
        self.end_headers();self.wfile.write(body)
    def do_GET(self):
        name=self.path.split('?')[0].split('/')[-1] or 'index.html'
        if name=='job':
            self.respond(json.dumps(self.server.job).encode(),'application/json');return
        file=runtime/name
        if not file.is_file():self.send_error(404);return
        self.respond(file.read_bytes(),mimetypes.guess_type(name)[0] or 'application/octet-stream')
    def do_POST(self):
        assert self.headers['Origin']==f'http://127.0.0.1:{self.server.server_port}'
        data=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        if self.path.endswith('/network'):
            assert data['url'].startswith('https://source.example/')
            body=torrent if '/get' in data['url'] else b'<h2>Fichier temoin</h2>'
            self.respond(json.dumps(dict(status=200,url=data['url'],headers={},body=base64.b64encode(body).decode())).encode(),'application/json')
        else:
            self.server.result=data;self.respond(b'','text/plain');self.server.done.set()
def check(chrome,action):
    s=ThreadingHTTPServer(('127.0.0.1',0),Broker)
    s.job=dict(module='temoin',action=action,code=script,query='deux mots',url='https://source.example/get')
    s.done=threading.Event()
    threading.Thread(target=s.serve_forever,daemon=True).start()
    try:
        with tempfile.TemporaryDirectory() as profile:
            flags=['--disable-gpu','--disable-dev-shm-usage','--headless','--user-data-dir='+profile]
            if os.environ.get('CHROMIUM_TEST_NO_SANDBOX')=='1':flags.append('--no-sandbox')
            p=subprocess.Popen([chrome,*flags,f'http://127.0.0.1:{s.server_port}/index.html'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            try:
                assert s.done.wait(60),action
                if action=='search':assert s.result['rows'][0]['name']=='Fichier temoin',s.result
                else:assert base64.b64decode(s.result['torrent'])==torrent,s.result
                print('OK · Python Nova local ·',action,flush=True)
            finally:p.terminate();p.wait(timeout=10)
    finally:s.shutdown();s.server_close()
if __name__=='__main__':
    for action in ['search','resolve']:check(sys.argv[1],action)
