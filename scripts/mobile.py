"""Install pinned mobile engines and Python modules inside the generated Android project."""
import hashlib
import json
import os
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
LOCK=json.loads((ROOT/'scripts/mobile-lock.json').read_text())
CACHE=Path(os.environ.get('PARTAGE_MOBILE_CACHE',ROOT/'.work/mobile-assets'))

def artifact(spec):
    CACHE.mkdir(parents=True,exist_ok=True)
    file=CACHE/spec['file']
    if not file.exists():
        with tempfile.NamedTemporaryFile(dir=CACHE,delete=False) as out:
            temp=Path(out.name)
            try:
                with urllib.request.urlopen(spec['url'],timeout=150) as r:shutil.copyfileobj(r,out)
                out.close()
                if hashlib.sha256(temp.read_bytes()).hexdigest()!=spec['sha256']:raise ValueError(spec['file'])
                temp.replace(file)
            finally:temp.unlink(missing_ok=True)
    if hashlib.sha256(file.read_bytes()).hexdigest()!=spec['sha256']:raise ValueError(str(file))
    return file

def prepare_mobile(target):
    runtime=target/'assets/python';runtime.mkdir(exist_ok=True,parents=True)
    native=target/'jniLibs/arm64-v8a';native.mkdir(exist_ok=True,parents=True)
    all_specs=[LOCK[k] for k in ('pyodide','novaprinter','kubo','i2pd','soul')]+LOCK['wheels']
    with ThreadPoolExecutor(5) as pool:list(pool.map(artifact,all_specs))
    with tarfile.open(artifact(LOCK['pyodide'])) as archive:
        for name in ('pyodide.mjs','pyodide.asm.mjs','pyodide.asm.wasm','pyodide-lock.json','python_stdlib.zip'):
            (runtime/name).write_bytes(archive.extractfile('package/'+name).read())
    with zipfile.ZipFile(runtime/'modules.zip','w',zipfile.ZIP_DEFLATED) as out:
        out.write(artifact(LOCK['novaprinter']),'novaprinter.py')
        for spec in LOCK['wheels']:
            with zipfile.ZipFile(artifact(spec)) as wheel:
                for n in wheel.namelist():
                    if not n.endswith('/') and ('.dist-info/' not in n or 'licen' in n.lower()):out.writestr(n,wheel.read(n))
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['dpkg-deb','-x',str(artifact(LOCK['kubo'])),tmp],check=True)
        shutil.copyfile(next(p for p in Path(tmp).rglob('ipfs') if p.is_file()),native/'libpartage_ipfs.so')
    with zipfile.ZipFile(artifact(LOCK['i2pd'])) as archive:
        (native/'libpartage_i2pd.so').write_bytes(archive.read('i2pd-aarch64'))
        for name in archive.namelist():
            if name.startswith('certificates/') and name.endswith('.crt'):
                dst=target/'assets/i2pd'/name;dst.parent.mkdir(parents=True,exist_ok=True);dst.write_bytes(archive.read(name))
    subprocess.run([os.environ.get('PYTHON','python3'),str(ROOT/'native/build.py'),str(native/'libpartage_reseaux.so')],check=True)
    shutil.copyfile(ROOT/'docs/exemples/archive_locale.py',runtime/'archive_locale.py')
