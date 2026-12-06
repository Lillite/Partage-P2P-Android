"""Assemble the pinned upstream Android sources and the Partage P2P integration."""
import argparse
import hashlib
import os
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request
from pathlib import Path
from servers import encode_met
import json

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / '.work'
PROJECT = WORK / 'android'
SOURCES = (
    ('torrent', 'proninyaroslav/libretorrent', '0dffe565ba94fff38e0eea4a326d01d38678d8fd', 'cb7d82f94dfcbda1e5c107630bd3d64353d7e110d550016b793d05054823113c'),
    ('mule', 'XG-DL/amule-android', 'f93fd072f8f555d7a7bfde7f1150257b9d38dc72', 'a9799364d0cc831282d7a81c6ab967cc3b744a30f1b6180b37c48b27762c498a'),
)
def upstream(entry):
    name, repo, commit, digest = entry
    archives = Path(os.environ.get('PARTAGE_SOURCE_CACHE', WORK / 'archives'))
    archives.mkdir(parents=True, exist_ok=True)
    path = archives / (commit + '.tar.gz')
    if not path.exists():
        with tempfile.NamedTemporaryFile(dir=archives, delete=False) as out:
            temp = Path(out.name)
            try:
                with urllib.request.urlopen('https://codeload.github.com/' + repo + '/tar.gz/' + commit, timeout=120) as res:
                    shutil.copyfileobj(res, out)
                out.close()
                if hashlib.sha256(temp.read_bytes()).hexdigest() != digest:
                    raise ValueError('Somme SHA-256 incorrecte pour ' + repo)
                temp.replace(path)
            finally:
                temp.unlink(missing_ok=True)
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError('Archive différente de la révision vérifiée : ' + repo)
    base = WORK / (name + '-' + commit)
    if not (base / '.prepared').is_file():
        base.mkdir(parents=True, exist_ok=True)
        with tarfile.open(path) as archive:
            for item in archive:
                relative = item.name.partition('/')[2]
                if not relative or not item.isfile():
                    continue
                dest = base / relative
                if not dest.resolve().is_relative_to(base.resolve()):
                    raise ValueError(relative)
                dest.parent.mkdir(parents=True, exist_ok=True)
                with archive.extractfile(item) as src, dest.open('wb') as out:
                    shutil.copyfileobj(src, out)
                dest.chmod(item.mode & 0o755)
        (base / '.prepared').touch()
    return base

def copytree(src, dest):
    shutil.copytree(src, dest, dirs_exist_ok=True, ignore=shutil.ignore_patterns('.prepared'))

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ui-tests", action="store_true", help="Préparer les classes et ressources Android pour Robolectric, sans les moteurs exécutables")
    args = parser.parse_args()
    torrent, mule = map(upstream, SOURCES)
    if PROJECT.exists():
        # This directory is exclusively generated. Download caches live next to it.
        shutil.rmtree(PROJECT)
    copytree(torrent, PROJECT)
    (PROJECT/'gradle/gradle-daemon-jvm.properties').unlink(missing_ok=True)
    target = PROJECT/'app/src/main'
    source = mule/'app/src/main'
    for folder in ('java', 'assets', 'jniLibs'):
        copytree(source/folder, target/folder)
    strip = os.environ.get('PARTAGE_STRIP') or shutil.which('llvm-strip') or shutil.which('aarch64-linux-gnu-strip')
    if strip:
        for lib in (target/'jniLibs/arm64-v8a').glob('*.so'):
            subprocess.run([strip, '--strip-debug', str(lib)], check=True)
    for folder in ('values','drawable-nodpi'):
        for file in (source/'res'/folder).iterdir():
            dst = target/'res'/folder/('mule_'+file.name if folder=='values' else file.name)
            dst.parent.mkdir(parents=True,exist_ok=True)
            shutil.copy2(file,dst)
    credits = target/'assets/licences'
    credits.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(mule/'LICENSE.md',credits/'aMule.md')
    shutil.copyfile(mule/'THIRD-PARTY-NOTICES.md',credits/'aMule-composants.md')
    copytree(mule/'licenses',credits/'aMule-composants')
    shutil.copyfile(torrent/'LICENSE.md',credits/'LibreTorrent.txt')
    copytree(ROOT/'android', target)
    rows=json.loads((target/'assets/serveurs.json').read_text())['serveurs']
    (target/'assets/amorce.met').write_bytes(encode_met([r for r in rows if r['etat']=='Réponse UDP eD2k' and 'eMule-Security' in r['annuaires']]))
    subprocess.run(['git', 'apply', '--no-index', str(ROOT/'scripts/integration.patch')],cwd=PROJECT,check=True)
    test_dir=PROJECT/'app/src/test/java/fr/lillite/partage'
    copytree(ROOT/'tests/android',test_dir)
    gradle=PROJECT/'app/build.gradle'
    gradle.write_text(gradle.read_text()+"\ndependencies { testImplementation 'org.robolectric:robolectric:4.15.1' }\n")
    if not args.ui_tests:
        from mobile import prepare_mobile
        prepare_mobile(target)
    print('Projet Android prêt dans', PROJECT)
if __name__=='__main__':
    main()
