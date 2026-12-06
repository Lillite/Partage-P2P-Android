"""Start two loopback BEP 5 nodes and run the Java DhtLookup command passed as arguments."""
import hashlib
import socket
import struct
import subprocess
import sys
import threading
def encode(value):
    if isinstance(value, bytes):
        return str(len(value)).encode()+b':'+value
    if isinstance(value, list):
        return b'l'+b''.join(map(encode,value))+b'e'
    return b'd'+b''.join(encode(k)+encode(value[k]) for k in sorted(value))+b'e'
def decode(data):
    pos=0
    def read():
        nonlocal pos
        token=data[pos:pos+1]
        if token in (b'd',b'l'):
            pos+=1
            if token==b'd':
                out={}
                while data[pos:pos+1]!=b'e':
                    key=read()
                    out[key]=read()
            else:
                out=[]
                while data[pos:pos+1]!=b'e':out.append(read())
            pos+=1
            return out
        if token==b'i':
            end=data.index(b'e',pos);n=int(data[pos+1:end]);pos=end+1;return n
        end=data.index(b':',pos);n=int(data[pos:end]);pos=end+1
        value=data[pos:pos+n];pos+=n;return value
    return read()
def compact(ip,port):
    return socket.inet_aton(ip)+struct.pack('!H',port)
def serve(udp,other):
    node_id=hashlib.sha1(udp.getsockname()[0].encode()).digest()
    contact=hashlib.sha1(other[0].encode()).digest()+compact(*other)
    while True:
        try: data,src=udp.recvfrom(6000)
        except OSError:return
        msg=decode(data)
        if b'q' not in msg:continue
        reply={b'id':node_id,b'nodes':contact}
        if msg[b'q']==b'get_peers' and msg[b'a'][b'info_hash'].hex()=='077f07def00d0000123400000000000000000000':
            reply.update({b'values':[compact('127.0.0.4',4567)],b'token':b'tok'})
        udp.sendto(encode({b't':msg[b't'],b'y':b'r',b'r':reply}),src)
if __name__=='__main__':
    hubs=[socket.socket(socket.AF_INET,socket.SOCK_DGRAM) for _ in range(2)]
    try:
        for i,s in enumerate(hubs):s.bind(('127.0.0.'+str(i+2),0))
        for i,s in enumerate(hubs):threading.Thread(target=serve,args=(s,hubs[1-i].getsockname()),daemon=True).start()
        subprocess.run(sys.argv[1:]+[hubs[0].getsockname()[0],str(hubs[0].getsockname()[1])],check=True,timeout=55)
    finally:
        for sock in hubs:sock.close()
