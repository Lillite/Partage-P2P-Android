set -uo pipefail
mkdir -p emulateur
.github/scripts/attendre-android.sh || exit 1
adb logcat -c || true
adb logcat -v threadtime > emulateur/logcat.txt 2>&1 &
adb shell getprop | grep dalvik.vm.heap
timeout 1500 ./gradlew :app:connectedOptimiseeTestsAndroidTest -Ppartage.testsOptimises -Pandroid.testInstrumentationRunnerArguments.class=fr.lillite.partage.LectureLongueTest; s=$?
grep -E " PartageEssai *:" emulateur/logcat.txt | sed -E 's/^.* PartageEssai *: //'
grep -E -A45 "FATAL EXCEPTION|Fatal signal|OutOfMemory|ANR in|\*\*\* \*\*\*" emulateur/logcat.txt | head -300
grep -E "ExoPlayerImplInternal|Loader  |MediaCodec.*rror|ForegroundService" emulateur/logcat.txt | head -60
exit $s
