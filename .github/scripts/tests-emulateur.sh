#!/usr/bin/env bash
# Lancé par tests-android.yml une fois l'émulateur démarré.
set -uo pipefail
mkdir -p emulateur
pkg=fr.lillite.partage

.github/scripts/attendre-android.sh || exit 1
# Mode avion : les tests ne doivent jamais joindre les vrais réseaux P2P.
adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || adb shell settings put global airplane_mode_on 1
adb shell svc wifi disable >/dev/null 2>&1 || true
adb shell svc data disable >/dev/null 2>&1 || true
sleep 10
.github/scripts/attendre-android.sh || exit 1

# Journal système complet, pour comprendre un échec.
adb logcat -c || true
adb logcat -v threadtime > emulateur/logcat.txt 2>&1 &
logcat=$!

# Pourquoi le système Android de l'émulateur (pas l'appli) est tombé : plantage Java ou natif de
# system_server, chien de garde, manque de mémoire.
diagnostic_systeme() {
  echo "::group::Diagnostic du système de l'émulateur"
  grep -E -A25 'FATAL EXCEPTION IN SYSTEM PROCESS|\*\*\* FATAL EXCEPTION|Fatal signal|WATCHDOG KILLING|Watchdog|lowmemorykiller|system_server.*(died|crash)|Abort message' emulateur/logcat.txt | head -120
  adb logcat -b crash -d 2>/dev/null | tail -80 || true
  echo "::endgroup::"
}

# Tests bloqués (#111) : la série complète dure maintenant 11 à 20 minutes (108 tests, chacun dans
# son processus avec l'orchestrateur). Elle n'est arrêtée que si elle n'avance plus : aucun test qui
# démarre ou qui finit dans le logcat, et rien d'écrit par Gradle, pendant 8 minutes. Une limite de
# 40 minutes pour toute la série, seconde tentative comprise, reste comme garde-fou de la durée du
# job (veille-progression.py). Dans les deux cas, on montre ce qui bloque (écran affiché, activité au
# premier plan, fils de l'appli, journal) puis on échoue : un blocage est un vrai problème, jamais
# relancé en silence, et il fait échouer le job même si une seconde tentative réussit. Seule
# exception (#401, plus bas) : une installation des APK perdue par adb avant tout test, où l'appli
# n'a jamais tourné, est relancée une fois, avec un avertissement.
diagnostic_blocage() {
  echo "::group::Diagnostic du blocage des tests"
  adb shell dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' || true
  adb shell dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|ResumedActivity|mLastPausedActivity' | head -10 || true
  adb exec-out screencap -p > emulateur/blocage.png 2>/dev/null || true
  # L'étape où la série attendait (installation, lancement ou tests) et les piles de Gradle et d'UTP
  # sont relevées par la veille AVANT l'arrêt de Gradle (etape-bloquee.py, #401) : après, UTP est
  # parti et peut avoir désinstallé les APK.
  local pid
  pid=$(adb shell pidof "$pkg" 2>/dev/null | tr -d '\r')
  echo "Processus de l'appli : ${pid:-aucun}"
  # Pile de chaque fil de l'appli (SIGQUIT écrit les piles dans le journal et /data/anr).
  if [ -n "$pid" ]; then
    adb shell kill -3 "$pid" >/dev/null 2>&1 || true
    sleep 5
  fi
  grep -E "TestRunner|MonitoringInstr|AndroidRuntime|ActivityManager: ANR|ActivityManager: Start proc|PackageManager|PackageInstaller|installd|Espresso|ComposeTest|${pid:-xxxx}" emulateur/logcat.txt | tail -200
  adb logcat -b crash -d 2>/dev/null | tail -60 || true
  echo "::endgroup::"
}

# PF-A4 : PARTAGE_TESTS_OPTIMISES=1 (parite-optimisee.yml) lance la même série sur la version
# optimisée (variante optimiseeTests, R8, non débogable) au lieu du débogage. Le singe, lui, est
# déjà fait sur la vraie version optimisée par parite-optimisee.sh.
optimises=${PARTAGE_TESTS_OPTIMISES:-}
# Rejeu à la demande (#326, lancement à la main de tests-android.yml) : PARTAGE_SINGE_GRAINE
# rejouée PARTAGE_SINGE_FOIS fois (20 au plus), sans les tests ; vide = passage normal.
rejouer=${PARTAGE_SINGE_GRAINE:-}
fois=${PARTAGE_SINGE_FOIS:-1}
case "$rejouer" in ''|*[!0-9]*) [ -n "$rejouer" ] && { echo "::error::Graine à rejouer invalide : « ${rejouer} »."; exit 1; } ;; esac
case "$fois" in ''|*[!0-9]*|0|???*) fois=1 ;; esac  # trois chiffres ou plus : hors des bornes
[ "$fois" -gt 20 ] && fois=20
if [ -n "$optimises" ]; then
  taches=(:app:connectedOptimiseeTestsAndroidTest -Ppartage.testsOptimises)
  echo "Tests Android sur la version optimisée (R8, non débogable)."
else
  taches=(:app:connectedDebugAndroidTest)
fi

bloque=0
debut_serie=
lancer_tests() {
  # Une seule durée maximale pour toute la série : la seconde tentative n'a que le temps qui reste
  # (au moins 5 minutes), pour que le job finisse avant sa propre limite et garde son diagnostic.
  local duree_max=${PARTAGE_TESTS_DUREE_MAX:-2400} reste
  [ -n "$debut_serie" ] || debut_serie=$SECONDS
  reste=$(( duree_max - (SECONDS - debut_serie) ))
  [ "$reste" -ge 300 ] || reste=300
  # 124 : la veille a arrêté la série et a déjà écrit pourquoi (blocage ou durée maximale).
  python3 .github/scripts/veille-progression.py --journal emulateur/logcat.txt --sortie emulateur/tests.txt \
    --sans-progres "${PARTAGE_TESTS_SANS_PROGRES:-480}" --total "$reste" \
    --avant-arret "python3 .github/scripts/etape-bloquee.py emulateur" --avant-arret-max 240 \
    -- ./gradlew "${taches[@]}"
  status=$?
  if [ "$status" -eq 124 ]; then
    echo "::error::Diagnostic de la série arrêtée ci-dessous, capture d'écran dans l'artefact (blocage.png)."
    diagnostic_blocage
    bloque=1
    status=1
  fi
}

status=0
# LD-39 : l'extension Python (Python 3.15) que les tests des extensions qBittorrent font vraiment
# tourner. Même clé de débogage que l'appli ; l'orchestrateur n'efface que les données de l'appli.
adb install -r extension-python/build/outputs/apk/debug/extension-python-debug.apk || {
  echo "::error::Impossible d'installer l'extension Python sur l'émulateur."
  exit 1
}
if [ -n "$rejouer" ]; then
  echo "Rejeu de la graine ${rejouer}, ${fois} fois : tests sur l'émulateur sautés."
else
lancer_tests
# #401 : l'installation des APK perdue par adb (la machine attend « adb install », l'émulateur
# n'installe plus rien ; vu deux fois sur Android 9). L'appli n'a jamais tourné : on relance le
# serveur adb et la série, une fois. Si la seconde série passe, c'est un avertissement, pas un
# échec ; si elle bloque encore, le job échoue comme avant. Le diagnostic reste dans le journal.
# début #401
relance_401=0
if [ "$bloque" -eq 1 ] && grep -qs '^installation perdue par adb' emulateur/etape.txt; then
  echo "::warning::Installation des APK perdue par adb avant le premier test (#401) : l'appli n'a pas tourné. Relance d'adb et seconde série."
  sleep 5
  if pgrep -af 'adb .*install' >/dev/null 2>&1; then
    echo "Processus d'installation encore présents avant la relance :"; pgrep -af 'adb .*install' || true
  fi
  adb kill-server >/dev/null 2>&1 || true
  adb start-server >/dev/null 2>&1 || true
  timeout 120 adb wait-for-device || { echo "::error::L'émulateur ne revient pas après la relance d'adb."; exit 1; }
  .github/scripts/attendre-android.sh || exit 1
  rm -rf app/build/outputs/androidTest-results/connected
  sleep 2  # adb kill-server a coupé « adb logcat » : le laisser finir avant de le vérifier
  if ! kill -0 "$logcat" 2>/dev/null; then
    adb logcat -v threadtime >> emulateur/logcat.txt 2>&1 &
    logcat=$!
  fi
  adb shell log -t PartageCI "Seconde série après une installation perdue par adb" >/dev/null 2>&1 || true
  mv emulateur/etape.txt emulateur/etape-premiere-serie.txt
  bloque=0
  relance_401=1
  lancer_tests
fi
# fin #401
# Le système de l'émulateur a lâché en cours de route (« System has crashed ») : ce n'est pas
# l'appli, mais l'émulateur Android 17 de la CI est fragile. On montre pourquoi, on attend qu'il
# revienne, et on relance les tests une fois.
systeme_tombe() { grep -rqs 'System has crashed' emulateur/tests.txt app/build/outputs/androidTest-results; }
# Gradle peut annoncer un succès alors que le système est tombé en route (tests manquants) :
# on regarde les résultats eux-mêmes, quel que soit le code de sortie.
# Une seule relance par job : après celle de #401, un système tombé est un échec direct.
if systeme_tombe && [ "$relance_401" -eq 1 ]; then
  diagnostic_systeme
  echo "::error::Le système de l'émulateur a planté pendant la série relancée après l'installation perdue : tests incomplets."
  status=1
elif systeme_tombe; then
  echo "::warning::Le système de l'émulateur a planté pendant les tests : diagnostic puis seconde tentative."
  diagnostic_systeme
  .github/scripts/attendre-android.sh || exit 1
  rm -rf app/build/outputs/androidTest-results/connected
  # Le journal est le signe de vie des tests pour la veille : si adb logcat s'est arrêté avec le
  # système, on le relance (à la suite du fichier), sinon une série saine passerait pour bloquée.
  if ! kill -0 "$logcat" 2>/dev/null; then
    adb logcat -v threadtime >> emulateur/logcat.txt 2>&1 &
    logcat=$!
  fi
  adb shell log -t PartageCI "Seconde tentative des tests" >/dev/null 2>&1 || true
  lancer_tests
  if systeme_tombe; then
    diagnostic_systeme
    echo "::error::Le système de l'émulateur est retombé pendant la seconde tentative : tests incomplets."
    status=1
  fi
fi
# Un blocage arrêté par la veille reste un échec, même si la seconde tentative a réussi.
if [ "$bloque" -eq 1 ]; then
  status=1
fi
# Si l'appli plante avant le premier test, Gradle peut annoncer un succès sans rien avoir lancé.
# Tests distincts (classe + nom) : un même test peut figurer dans plusieurs rapports XML.
n=$(python3 -c '
import pathlib, sys, xml.etree.ElementTree as ET
vus = set()
for f in pathlib.Path(sys.argv[1]).rglob("TEST-*.xml"):
    try:
        vus |= {(c.get("classname"), c.get("name")) for c in ET.parse(f).getroot().iter("testcase")}
    except ET.ParseError:
        pass
print(len(vus))
' app/build/outputs/androidTest-results/connected 2>/dev/null || echo 0)
# Nombre de tests attendus : les @Test des sources androidTest (l'orchestrateur les lance tous).
attendus=$(grep -rhoE '^\s*@Test\b' app/src/androidTest | wc -l)
echo "Tests exécutés sur l'émulateur : ${n:-0} sur ${attendus}"
# Tests qui ont passé leur tour (hypothèse non remplie) : vert pour Gradle, mais rien n'a été
# vérifié ; on le dit dans le journal du job, avec la raison (les rapports XML ne sont pas lisibles
# hors de l'artefact).
python3 -c '
import pathlib, sys, xml.etree.ElementTree as ET
vus = {}
for f in pathlib.Path(sys.argv[1]).rglob("TEST-*.xml"):
    try:
        for c in ET.parse(f).getroot().iter("testcase"):
            s = c.find("skipped")
            if s is not None:
                lignes = (s.get("message") or s.text or "").strip().splitlines()
                vus[(c.get("classname"), c.get("name"))] = (lignes[0] if lignes else "sans raison")[:300]
    except ET.ParseError:
        pass
for (cls, name), why in sorted(vus.items()):
    print(f"::warning::Test passé sans rien vérifier : {cls}.{name} : {why}")
print(f"Tests passés sans rien vérifier : {len(vus)}")
' app/build/outputs/androidTest-results/connected 2>/dev/null || true
# Ce que les essais disent d'eux-mêmes (étiquette PartageEssai du logcat) : façon retenue, résultat.
grep -E " PartageEssai *:" emulateur/logcat.txt | sed -E 's/^.* PartageEssai *: /Essai : /' | tail -40 || true
# PF-E4 : un écran resté en mémoire (fuite) laisse son tas ; on écrit ici qui le garde, champ par champ.
# Lecture par find -print0 : le dossier de l'émulateur a des espaces (« test(AVD) - 9 »).
while IFS= read -r -d '' f; do
  echo "::group::Fuite : qui garde l'écran ($(basename "$f"))"
  timeout 600 python3 .github/scripts/resume-tas-gardiens.py --chemins fr.lillite.partage.MainActivity "$f" < /dev/null 2>&1 | tail -20 || true
  echo "::endgroup::"
  # Jamais sans fichier : « gzip -f - » attendrait l'entrée standard sans fin (vu sur la PR 244).
  [ -f "$f" ] && { gzip -f "$f" < /dev/null || true; }
done < <(find app/build/outputs/connected_android_test_additional_output -name 'fuite-*.hprof' -print0 2>/dev/null)
if [ "${n:-0}" -gt 0 ] && [ "${n:-0}" -lt "$attendus" ]; then
  echo "::error::Seulement ${n} tests sur ${attendus} ont tourné sur l'émulateur : la série s'est arrêtée en route."
  status=1
fi
if [ "${n:-0}" -eq 0 ]; then
  echo "::error::Aucun test n'a tourné sur l'émulateur (voir logcat.txt)."
  find app/build/outputs/androidTest-results app/build/reports/androidTests -type f 2>/dev/null | head -20
  grep -E "TestRunner|AndroidRuntime|Orchestrator|FATAL|Instrumentation|crash" emulateur/logcat.txt | tail -80
  adb logcat -b crash -d | tail -60 || true
  status=1
fi
fi

.github/scripts/attendre-android.sh || exit 1

# Manque de mémoire (#192, #326) : l'appli est morte, son tas avec elle, et les artefacts ne se
# téléchargent pas toujours. Pendant chaque passage du singe, le tas Java est relevé toutes les
# 3 s ; dès qu'il dépasse 75 % de la limite, il est vidé (am dumpheap) et le journal affiche les
# classes et les objets qui l'occupent (releve-tas.py), puis qui les garde (resume-tas-gardiens.py).
# Dès le premier passage (#326 : graine 1203, plein une fois, rejouée sans dépasser 14 Mo) ; si
# le tas n'a pas été pris au premier, la graine est rejouée une fois pour le diagnostic seulement.
# L'échec du premier passage est déjà compté, il n'est jamais effacé.
limite_tas() { # en Ko
  local limite
  limite=$(adb shell getprop dalvik.vm.heapgrowthlimit < /dev/null | tr -d '\r')
  case "$limite" in
    *[!0-9]*m|m|'') limite=196608 ;;  # forme inattendue (« 1.5g », vide) : 192 Mo, valeur des émulateurs
    *m) limite=$(( ${limite%m} * 1024 )) ;;
    *g) case "${limite%g}" in ''|*[!0-9]*) limite=196608 ;; *) limite=$(( ${limite%g} * 1048576 )) ;; esac ;;
    *) limite=196608 ;;
  esac
  echo "$limite"
}

surveiller_tas() { # pid du singe, seuil (Ko), vidage (.hprof), courbe (.txt) ; rend 0 si le seuil est franchi
  local singe_pid=$1 seuil=$2 hprof=$3 courbe=$4 pid ko pris=1
  : > "$courbe"
  rm -f "$hprof"
  while kill -0 "$singe_pid" 2>/dev/null; do
    pid=$(adb shell pidof "$pkg" < /dev/null 2>/dev/null | tr -d '\r')
    if [ -n "$pid" ]; then
      # Ligne « Dalvik Heap » de dumpsys meminfo : ses trois dernières colonnes sont Heap Size,
      # Heap Alloc et Heap Free (en Ko) ; la limite porte sur Heap Alloc.
      ko=$(adb shell dumpsys meminfo "$pid" < /dev/null 2>/dev/null | awk '$1 == "Dalvik" && $2 == "Heap" {print $(NF-1); exit}')
      echo "$(date +%H:%M:%S) ${ko:-?} Ko" >> "$courbe"
      if [ "$pris" = 1 ] && [ "${ko:-0}" -ge "$seuil" ] 2>/dev/null; then
        pris=0
        echo "Tas à ${ko} Ko : vidage."
        # -g : ramasse-miettes d'abord (Android 10 et plus), pour ne compter que les objets vivants.
        if timeout 120 adb shell am dumpheap -g "$pid" /data/local/tmp/tas.hprof < /dev/null \
            || timeout 120 adb shell am dumpheap "$pid" /data/local/tmp/tas.hprof < /dev/null; then
          # am dumpheap rend la main avant la fin de l'écriture sur les anciens Android : on attend
          # que la taille du fichier ne bouge plus.
          local avant=-1 apres=0
          while [ "$avant" != "$apres" ]; do
            avant=$apres; sleep 3
            apres=$(adb shell stat -c %s /data/local/tmp/tas.hprof < /dev/null 2>/dev/null | tr -d '\r')
          done
          adb pull /data/local/tmp/tas.hprof "$hprof" < /dev/null >/dev/null 2>&1 || true
          adb shell rm -f /data/local/tmp/tas.hprof < /dev/null || true
        fi
      fi
    fi
    sleep 3
  done
  return "$pris"
}

analyser_tas() { # vidage (.hprof) : classes, objets, puis qui les garde
  python3 .github/scripts/releve-tas.py "$1" 30 || true
  # Qui garde ces objets en vie : chaîne champ par champ jusqu'à un champ statique ou une racine
  # (resume-tas-gardiens.py, 10 niveaux au plus). Plus lent : borné à 15 min.
  timeout 900 python3 .github/scripts/resume-tas-gardiens.py "$1" 30 2>&1 \
    | awk '/^Classes de l.appli/{f=1} f || /Error|Traceback/' || echo "::warning::Remontée des gardiens interrompue (délai ou vidage illisible)."
  gzip -f "$1" || true  # gardé dans l'artefact, compressé
}

pic_du_tas() { # courbe (.txt), graine : le plus haut relevé, pour suivre le tas de passage en passage
  local pic
  pic=$(awk '$2 ~ /^[0-9]+$/ && $2 > m {m = $2} END {print m + 0}' "$1" 2>/dev/null)
  echo "Pic du tas Java relevé : $(( ${pic:-0} / 1024 )) Mo (graine $2, un relevé toutes les 3 s environ)"
}

tas_de_l_appli() { # destination (.hprof) : le vidage fait par l'appli à son manque de mémoire (OomDump)
  local taille
  # L'appli écrit le vidage avant de mourir ; on attend que sa taille ne bouge plus (2 min au plus).
  for _ in $(seq 40); do
    taille=$(adb shell run-as "$pkg" stat -c %s files/tas-oom.hprof < /dev/null 2>/dev/null | tr -d '\r')
    case "$taille" in ''|*[!0-9]*) return 1 ;; esac
    sleep 3
    [ "$taille" = "$(adb shell run-as "$pkg" stat -c %s files/tas-oom.hprof < /dev/null 2>/dev/null | tr -d '\r')" ] && break
  done
  adb exec-out run-as "$pkg" cat files/tas-oom.hprof < /dev/null > "$1" 2>/dev/null || true
  adb shell run-as "$pkg" rm -f files/tas-oom.hprof < /dev/null >/dev/null 2>&1 || true
  [ -s "$1" ] || { echo "::warning::Vidage du tas fait par l'appli illisible ($1)."; return 1; }
}

releve_tas() { # graine, nombre de gestes
  local graine=$1 gestes=$2 limite seuil hprof="emulateur/tas-$1.hprof" courbe="emulateur/tas-$1.txt" pris=1
  limite=$(limite_tas)
  seuil=$(( limite * 3 / 4 ))
  echo "::group::Relevé du tas Java (graine ${graine} rejouée, limite $(( limite / 1024 )) Mo, vidage à $(( seuil / 1024 )) Mo)"
  adb shell pm clear "$pkg" >/dev/null 2>&1 || true
  for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK \
           android.permission.WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "$p" >/dev/null 2>&1 || true
  done
  adb shell run-as "$pkg" sh -c "'mkdir -p files && touch files/vidage-oom'" < /dev/null >/dev/null 2>&1 || true
  adb shell monkey -p "$pkg" -s "$graine" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 \
    --ignore-security-exceptions -v "$gestes" > "emulateur/singe-${graine}-tas.txt" 2>&1 < /dev/null &
  local singe_pid=$!
  surveiller_tas "$singe_pid" "$seuil" "$hprof" "$courbe" && pris=0
  wait "$singe_pid" 2>/dev/null || true
  echo "Évolution du tas Java pendant le second passage (toutes les 3 s environ) :"
  tail -40 "$courbe"
  if [ ! -s "$hprof" ]; then
    tas_de_l_appli "$hprof" && echo "Vidage fait par l'appli au moment du manque de mémoire."
  fi
  if [ -s "$hprof" ]; then
    analyser_tas "$hprof"
  elif [ "$pris" = 1 ]; then
    echo "::warning::Le tas n'a pas dépassé $(( seuil / 1024 )) Mo au second passage (graine ${graine}) : manque de mémoire non reproduit, pas de vidage."
  else
    echo "::warning::Vidage du tas demandé mais non récupéré (graine ${graine})."
  fi
  grep -m1 -A3 -E '// CRASH' "emulateur/singe-${graine}-tas.txt" || true
  echo "::endgroup::"
}

# Singe : gestes au hasard (touches, glissements, retour…) dans l'appli seule, en partant d'une
# appli neuve (assistant de premier lancement compris). La graine s'affiche : un plantage se
# rejoue avec la même graine. Les graines qui ont déjà trouvé un plantage (graines-singe.txt)
# sont rejouées à chaque fois, pour vérifier qu'il ne revient pas ; puis une graine nouvelle.
singe() { # graine, nombre de gestes, [essai]
  local graine=$1 gestes=$2 essai=${3:-1} sortie="emulateur/singe-$1.txt" verdict
  adb shell pm clear "$pkg" >/dev/null 2>&1 || true
  for p in android.permission.POST_NOTIFICATIONS android.permission.ACCESS_LOCAL_NETWORK \
           android.permission.WRITE_EXTERNAL_STORAGE; do
    adb shell pm grant "$pkg" "$p" >/dev/null 2>&1 || true
  done
  # #326 : l'appli de débogage vide elle-même son tas si elle manque de mémoire (OomDump), à la
  # demande du robot seulement (fichier témoin dans son propre dossier, posé par run-as).
  adb shell run-as "$pkg" sh -c "'mkdir -p files && touch files/vidage-oom'" < /dev/null >/dev/null 2>&1 || true
  adb logcat -b crash -c >/dev/null 2>&1 || true
  echo "Singe : graine ${graine}, ${gestes} gestes"
  adb shell monkey -p "$pkg" -s "$graine" --throttle 50 --pct-syskeys 0 --pct-appswitch 0 \
    --ignore-security-exceptions -v "$gestes" > "$sortie" 2>&1 < /dev/null &
  local singe_pid=$! seuil hprof="emulateur/tas-${graine}-premier-${essai}.hprof" plein=1 vide=1
  seuil=$(( $(limite_tas) * 3 / 4 ))
  # #326 : le tas relevé dès ce premier passage, vidé au-delà de 75 % de la limite.
  surveiller_tas "$singe_pid" "$seuil" "$hprof" "emulateur/tas-${graine}-premier-${essai}.txt" && plein=0
  wait "$singe_pid" 2>/dev/null || true
  [ -s "$hprof" ] && vide=0
  pic_du_tas "emulateur/tas-${graine}-premier-${essai}.txt" "$graine"
  verdict=$(.github/scripts/singe-verdict.sh "$sortie" "$pkg")
  local oom="emulateur/tas-${graine}-oom-${essai}.hprof"
  # Sans regarder la sortie du singe : l'écriture du vidage peut faire geler l'appli, et le singe
  # s'arrête alors sur le gel avant d'avoir écrit OutOfMemoryError. pm clear efface tout vidage
  # ancien au début du passage : un vidage présent vient forcément de celui-ci.
  if tas_de_l_appli "$oom"; then
    echo "::group::Tas Java vidé par l'appli au moment du manque de mémoire (graine ${graine}, essai ${essai})"
    analyser_tas "$oom"
    echo "::endgroup::"
    vide=0
  fi
  if [ "$plein" = 0 ]; then
    # Un tas au-delà de 75 % de la limite n'est pas normal (une vingtaine de Mo d'habitude),
    # même si l'appli a tenu jusqu'au bout : c'est le défaut à corriger.
    echo "::warning::Tas Java au-delà de $(( seuil / 1024 )) Mo pendant le singe (graine ${graine}, essai ${essai}) : vidage demandé (#326)."
    echo "::group::Relevé du tas Java pendant le singe (graine ${graine}, essai ${essai}, vidage à $(( seuil / 1024 )) Mo)"
    tail -40 "emulateur/tas-${graine}-premier-${essai}.txt"
    if [ -s "$hprof" ]; then analyser_tas "$hprof"; else echo "::warning::Vidage du tas demandé mais non récupéré (graine ${graine})."; fi
    echo "::endgroup::"
  fi
  if [ "${verdict%% *}" = autre ]; then
    # Un AUTRE processus a gelé ou planté (vu le 16 déc. : ANR de com.android.systemui:screenshot,
    # graine 505) : le singe s'arrête, mais l'appli n'y est pour rien. Signalé, sortie gardée, et
    # la même graine est rejouée UNE fois pour que l'appli reçoive bien tous ses gestes.
    echo "::warning::Le singe s'est arrêté sur un gel ou un plantage de ${verdict#autre }, pas de l'appli (graine ${graine}, essai ${essai})."
    grep -iA12 -m1 -E '// (CRASH|NOT RESPONDING)' "$sortie" || true
    cp "$sortie" "emulateur/singe-${graine}-autre-${essai}.txt" 2>/dev/null || true
    if [ "$essai" -lt 2 ]; then
      singe "$graine" "$gestes" 2
    else
      echo "::warning::Deuxième arrêt sur un autre processus (graine ${graine}) : passe du singe partielle."
    fi
  elif [ "$verdict" = appli ]; then
    echo "::error::Le singe a fait planter ou geler l'appli, ou n'a pas pu la lancer (graine ${graine}). Détails : artefact, fichier singe-${graine}.txt."
    if [ "$plein" = 0 ] && grep -q '// NOT RESPONDING' "$sortie" && ! grep -q '// CRASH' "$sortie"; then
      # am dumpheap fige l'appli le temps du vidage : ce gel vient probablement de lui. L'échec
      # reste compté, parce que le tas plein qui a déclenché le vidage est le vrai défaut.
      echo "::error::Gel probablement causé par le vidage du tas, déclenché au-delà de $(( seuil / 1024 )) Mo (graine ${graine}) : le défaut est le tas plein, voir son relevé (#326)."
    fi
    echo "--- Derniers gestes avant le plantage ---"
    grep -iB40 -m1 -E '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie" | grep -E '^:|Sending|Switch|Allowing' | tail -40
    echo "--- Plantage ---"
    grep -iA150 -E '// (CRASH|NOT RESPONDING)|monkey aborted' "$sortie" | head -220
    echo "--- Pile complète (journal des plantages d'Android) ---"
    adb logcat -b crash -d | tail -150 || true
    if grep -q '// NOT RESPONDING' "$sortie"; then
      # Appli gelée (ANR) : la pile du fil principal dit ce qui le bloque. Android la range dans
      # la « dropbox » (lisible sans root) quelques secondes après l'avoir relevée : on attend,
      # puis on ne garde que la DERNIÈRE entrée (la dropbox garde aussi les gels précédents).
      sleep 10
      timeout 60 adb shell dumpsys dropbox --print data_app_anr < /dev/null > "emulateur/anr-${graine}-tout.txt" 2>/dev/null || true
      awk -v pkg="$pkg" '/^====================/{if (index(bloc, "Process: " pkg "\n")) garde=bloc; bloc=""} {bloc=bloc $0 "\n"} END{if (index(bloc, "Process: " pkg "\n")) garde=bloc; printf "%s", garde}' "emulateur/anr-${graine}-tout.txt" > "emulateur/anr-${graine}.txt" || true
      [ -s "emulateur/anr-${graine}.txt" ] || echo "::warning::Aucune pile de gel de $pkg dans la dropbox (voir anr-${graine}-tout.txt)."
      echo "--- Piles au moment du gel (dropbox data_app_anr, dernière entrée de l'appli) ---"
      grep -A80 -E '^"main"|^"(DefaultDispatcher|Partage|arch_disk|kotlinx)' "emulateur/anr-${graine}.txt" | head -400 || true
    fi
    if grep -q 'OutOfMemoryError' "$sortie" && [ "$vide" = 1 ]; then
      releve_tas "$graine" "$gestes"  # aucun vidage récupéré à ce passage : la graine est rejouée
    fi
    status=1
  elif [ "$verdict" = systeme ]; then
    # L'émulateur lui-même (pas l'appli) a lâché en cours de route : on le signale sans échouer.
    echo "::warning::Le système de l'émulateur a lâché pendant le singe (pas l'appli) : test partiel."
    tail -3 "$sortie"
    diagnostic_systeme
  elif [ "$verdict" = ok ]; then
    tail -3 "$sortie"
  else
    echo "::error::Verdict du singe illisible (« ${verdict} », graine ${graine}) : compté comme un échec."
    tail -3 "$sortie"
    status=1
  fi
}

if [ -n "$optimises" ]; then
  kill "$logcat" 2>/dev/null || true
  exit "$status"
fi
./gradlew :app:installDebug || status=$?
# Lecture par le descripteur 3 : les « adb shell » du singe lisent l'entrée standard et
# avaleraient sinon les lignes suivantes du fichier (graines sautées sans message).
if [ -n "$rejouer" ]; then
  # Rejeu à la demande (#326) : une seule graine, plusieurs fois, pour provoquer un défaut
  # intermittent ; chaque passage garde sa sortie.
  for i in $(seq "$fois"); do
    echo "--- Rejeu ${i} sur ${fois} de la graine ${rejouer} ---"
    singe "$rejouer" 3000
    # Tous les fichiers de ce passage (seconde tentative et second passage compris) dans son dossier.
    mkdir -p "emulateur/rejeu-${i}"
    for f in emulateur/singe-"${rejouer}"*.txt emulateur/tas-"${rejouer}"[.-]* emulateur/anr-"${rejouer}"[.-]*; do
      [ -f "$f" ] && mv "$f" "emulateur/rejeu-${i}/"
    done
  done
else
  .github/scripts/essai-secours.sh emulateur || status=1
  while read -r graine gestes _ <&3; do
    case "$graine" in ''|'#'*) continue ;; esac
    singe "$graine" "${gestes:-3000}"
  done 3< .github/scripts/graines-singe.txt
  singe "$SEED" 3000
fi

kill "$logcat" 2>/dev/null || true
exit "$status"
