"""Run the search and interrupted single-peer tests with pinned dependencies on Linux x86_64."""
import hashlib
import os
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".work" / "tests"
MAVEN = "https://repo.maven.apache.org/maven2/"
ARTIFACTS = (
    ("org/json", "json", "20250517", "3ea61b2a06e31edf1c91134fe9106b0ebb16628be169f3db75bc7a2b06b45796"),
    ("org/jsoup", "jsoup", "1.21.2", "f05496e255734759f0d4b5632da7b24f81313147c78c69e90ad045d096191344"),
    ("org/libtorrent4j", "libtorrent4j", "2.1.0-38", "bf8ebde8d9fc20af129f26f28c01d8cfd91d87b831b44dabbe0705d9dc910243"),
    ("org/libtorrent4j", "libtorrent4j-linux", "2.1.0-38", "246c4c916da5787039206a71522990a6c321d04c1e498bcd73c34a5ae1dad336"),
)


def main():
    CACHE.mkdir(parents=True, exist_ok=True)
    jars = []
    for group, name, version, digest in ARTIFACTS:
        filename = f"{name}-{version}.jar"
        path = CACHE / filename
        if not path.exists():
            with urllib.request.urlopen(f"{MAVEN}{group}/{name}/{version}/{filename}", timeout=90) as res:
                data = res.read()
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(filename)
            path.write_bytes(data)
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            raise ValueError(filename)
        jars.append(path)
    with zipfile.ZipFile(jars[-1]) as native:
        with native.open("lib/x86_64/libtorrent4j.so") as src, (CACHE / "libtorrent4j.so").open("wb") as dst:
            shutil.copyfileobj(src, dst)
    classpath = os.pathsep.join(str(p) for p in [CACHE, *jars[:-1]])
    sources = [ROOT / "android/java/fr/lillite/partage/SearchEngine.java",
               ROOT / "tests/SearchCases.java", ROOT / "tests/OnePeer.java", ROOT / "tests/DhtLookup.java"]
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", classpath, "-d", str(CACHE), *sources], check=True)
    for test in ("fr.lillite.partage.SearchCases", "OnePeer"):
        subprocess.run(["java", f"-Djava.library.path={CACHE}", "-cp", classpath, test], check=True)

    subprocess.run([sys.executable, str(ROOT / "tests/dht_fixture.py"), "java", f"-Djava.library.path={CACHE}", "-cp", classpath, "DhtLookup"], check=True)

if __name__ == "__main__":
    main()
