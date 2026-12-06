"""Build the Android worker and harden TLS validation of encrypted hub connections."""
from pathlib import Path
import os, shutil, subprocess, sys
ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'.work'/'go-worker'
def build(dest, android=True):
    env=os.environ.copy()
    OUT.mkdir(parents=True,exist_ok=True)
    for p in (ROOT/'native').glob('*.go'): shutil.copyfile(p,OUT/p.name)
    for name in ('go.mod','go.sum'):
        if (ROOT/'native'/name).exists(): shutil.copyfile(ROOT/'native'/name,OUT/name)
    def go(*args, capture=False):
        result=subprocess.run(['go',*args],cwd=OUT,env=env,check=True,text=True,capture_output=capture)
        return result.stdout if capture else ''
    import json
    dep=json.loads(go('mod','download','-json','github.com/aler9/dctk',capture=True))
    local=OUT/'dctk'
    if not local.exists():shutil.copytree(dep['Dir'],local)
    name=local/'hubconn.go'
    text=(Path(dep['Dir'])/'hubconn.go').read_text()
    text=text.replace('InsecureSkipVerify: true,','ServerName: h.client.hubHostname,\n                MinVersion: tls.VersionTLS12,')
    text=text.replace('fmt.Sprintf("%s:%d", h.client.hubSolvedIP, h.client.hubPort)', 'net.JoinHostPort(h.client.hubSolvedIP, fmt.Sprint(h.client.hubPort))')
    before='case *protoadc.AdcBInfos:'
    if before not in text: raise RuntimeError("Révision de dctk incompatible")
    text=text.replace(before,before+"""
        if msg.Pkt.ID == h.client.adcSessionID && h.state != hubInitialized {
            h.state = hubInitialized
            h.handleHubInitialized()
        }
""")
    name.chmod(0o644);name.write_text(text)
    download=local/'download.go'
    data=(Path(dep['Dir'])/'download.go').read_text()
    data=data.replace('if d.length == 0 {','if d.conf.isFilelist && d.length > 16<<20 { return fmt.Errorf("compressed file list exceeds 16 MiB") }; if d.length == 0 {')
    data=data.replace('_, err = io.Copy(destf, bzip2.NewReader(srcf))','var written int64; written, err = io.Copy(destf, io.LimitReader(bzip2.NewReader(srcf), (32<<20)+1)); if written > 32<<20 { err = fmt.Errorf("expanded file list exceeds 32 MiB") }')
    download.chmod(0o644);download.write_text(data)
    go('mod','edit','-replace','github.com/aler9/dctk=./dctk')
    sys.path.insert(0,str(ROOT/'scripts'))
    from mobile import artifact, LOCK
    import tarfile
    sl=OUT/'soul'
    if not sl.exists():
        archive=artifact(LOCK['soul'])
        with tarfile.open(archive) as tb:
            tb.extractall(OUT,filter='data')
        (OUT/'soul-5890ce23f4099f88169a698767ae7f8bf0f928ab').rename(sl)
    state=sl/'client/state.go'
    data=state.read_text()
    if 'LocalName string' not in data:
        data=data.replace('type File struct {','type File struct {\n LocalName string')
        data=data.replace('path.Join(s.client.config.DownloadFolder, path.Base(f.Name))','path.Join(s.client.config.DownloadFolder, path.Base(f.LocalName))').replace('path.Join(s.client.config.DownloadFolder, f.Name)','path.Join(s.client.config.DownloadFolder, path.Base(f.LocalName))').replace('defer p.Relays.PlaceInQueueResponse.Close()', 'defer placeInQueue.Close()')
        state.write_text(data)
    data=state.read_text()
    event='case que := <-s.addToQueue:'
    if 's.client.config.SharedFiles == 0 { continue }' not in data:
        if data.count(event)!=1: raise RuntimeError("Révision de soul incompatible")
        state.write_text(data.replace(event,event+'\n                if s.client.config.SharedFiles == 0 { continue }'))
    # F connections belong to a file transfer; unlike P and D, New returns no relay context for them.
    data=state.read_text()
    if 'if ctx != nil { go s.count(ctx, connType, p) }' not in data:
        if data.count('go s.count(ctx, connType, p)')!=1: raise RuntimeError("État Soulseek incompatible")
        data=data.replace('go s.count(ctx, connType, p)','if ctx != nil { go s.count(ctx, connType, p) }')
        begin=data.index('var readSoFar int64')
        end=data.index('status <- string(StatusReceived)',begin)+len('status <- string(StatusReceived)')
        data=data[:begin]+'''remaining := int64(f.Size)-info.Size()
        if remaining < 0 { e <- errors.New("invalid file length"); return }
        for remaining > 0 {
            block := int64(HundredKb)
            if block > remaining { block = remaining }
            fileConn.SetReadDeadline(time.Now().Add(2*time.Minute))
            n, err := io.CopyN(localFile,fileConn,block)
            if err != nil { e <- err; return }
            remaining -= n
        }
        if err := localFile.Close(); err != nil { e <- err; return }
        e <- peer.ErrComplete'''+data[end:]
        state.write_text(data)
    go('mod','edit','-replace','github.com/bh90210/soul=./soul')
    if android:env.update(GOOS='android',GOARCH='arm64',CGO_ENABLED='0')
    go('build','-buildvcs=false','-mod=mod','-trimpath','-ldflags','-s -w','-o',str(Path(dest).resolve()),'.')
if __name__=='__main__':build(sys.argv[1], '--host' not in sys.argv)
