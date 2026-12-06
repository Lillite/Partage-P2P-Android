"""One refusal followed by an IPv6 ADCS transfer that requires the mobile certificate."""
import base64
import bz2
from contextlib import closing
import hashlib
import os
from pathlib import Path
import socket
import ssl
import subprocess
import tempfile
from hub_room import Peer


def b32(data):
    return base64.b32encode(data).decode().rstrip('=')


def scenario(base):
    cert=base/'cert.pem';key=base/'key.pem';share=base/'files.xml.bz2'
    subprocess.run(['openssl','req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:prime256v1','-nodes',
                    '-keyout',key,'-out',cert,'-days','1','-subj','/CN=Fixture'],check=True,capture_output=True)
    fingerprint='SHA256/'+b32(hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).digest())
    cid=b32(bytes(range(24)))
    share.write_bytes(bz2.compress(b'<FileListing Version="1" Base="/"><Directory Name="Archives"/></FileListing>'))
    with socket.socket() as hub:
        hub.bind(('127.0.0.1',0));hub.listen();hub.settimeout(15)
        mobile=Peer(base,'mobile')
        try:
            mobile.send('open',network='dc',address=f'adc://127.0.0.1:{hub.getsockname()[1]}',nick='Telephone')
            with closing(hub.accept()[0]) as conn, conn.makefile('rb') as stream:
                conn.settimeout(15)
                assert stream.readline().startswith(b'HSUP ')
                conn.sendall(b'ISUP ADBASE ADTIGR\nISID AAAA\n')
                inf=stream.readline().decode().strip()
                fields=dict((v[:2],v[2:]) for v in inf.split()[2:])
                assert 'KP' in fields and 'TCP4' not in fields['SU']
                conn.sendall((inf+'\n'+f'BINF BBBB ID{cid} NIArchive I6::1 SUTCP6,ADCS SS1024 KP{fingerprint}\n').encode())
                mobile.wait('connected');mobile.wait('member',peer='Archive',mode='Actif')
                mobile.send('browse',peer='Archive',folder='/')
                assert stream.readline().startswith(b'DRCM AAAA BBBB ADCS/0.10 ')
                conn.sendall(b'ISTA 140 Hub\\swarning\n')
                mobile.wait('hubinfo',name='warning')
                conn.sendall(b'ESTA BBBB AAAA 153 Slots\\sfull\n')
                refused=mobile.wait('listfail',peer='Archive')
                assert '53' in refused['detail'] and 'Slots' in refused['detail'],refused
                with subprocess.Popen([os.environ['TLS_FIXTURE'],cert,key,share,fields['KP'],fields['ID'],cid],stdout=subprocess.PIPE,text=True) as peer:
                    try:
                        port=int(peer.stdout.readline())
                        other=b32(bytes(range(1,25)))
                        conn.sendall(f'BINF CCCC ID{other} NIBusy I4127.0.0.1 SUTCP4 SS10\n'.encode())
                        mobile.wait('member',peer='Busy')
                        mobile.send('findlist')
                        assert stream.readline().startswith(b'DRCM AAAA CCCC ')
                        conn.sendall(b'DSTA CCCC AAAA 153 Busy\n')
                        mobile.wait('listfail',peer='Busy')
                        mobile.wait('finding',peer='Archive')
                        rcm=stream.readline().decode().split()
                        assert rcm[:4]==['DRCM','AAAA','BBBB','ADCS/0.10'],rcm
                        conn.sendall(f'ECTM AAAA BBBB ADCS/0.10 {port} ignored\n'.encode())
                        conn.sendall(f'ECTM BBBB AAAA ADCS/0.10 {port} {rcm[4]}\n'.encode())
                        folder=mobile.wait('folder',peer='Archive')
                        assert folder['rows'][0]['name']=='Archives',folder
                        assert peer.wait(timeout=8)==0
                    finally:
                        if peer.poll() is None:peer.kill()
                conn.sendall(b'BMSG BBBB Toujours\\sen\\sligne\n')
                mobile.wait('chat',peer='Archive',detail='Toujours en ligne')
                print('ADC OK : refus en écho, repli vers une autre source, invitation ECTM et réception de liste en IPv6 avec certificat client validé.')
        finally:mobile.close()


if __name__=='__main__':
    with tempfile.TemporaryDirectory() as work:scenario(Path(work))
