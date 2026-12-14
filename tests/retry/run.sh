#!/bin/sh
# API 37 offline Robolectric fixture. See tests/vpnstats/run.sh for the
# dependency and resource layout. Requires Python 3 and local sockets.
set -eu
cd "$(dirname "$0")"
: "${ROBO_DIR:?set absolute Robolectric workspace}" "${ANDROID_JAR:?set absolute android.jar path}"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
cp guest.py "$dest/libguest.so"
chmod 700 "$dest/libguest.so"
# Keep an isolated resource fixture and omit real Linux images. The guest
# protocol peer needs only empty files. Reading the original resource config
# also works when a parallel UI test subsequently repacks its resource APK.
python3 - "$ROBO_DIR" "$dest" <<'PY'
from pathlib import Path
from zipfile import ZipFile, BadZipFile
import sys,time
src, dest = map(Path,sys.argv[1:])
config = Path('com/android/tools/test_config.properties')
data = (src/'classes'/config).read_text()
res = next(s for s in data.splitlines() if s.startswith('android_resource_apk=')).split('=',1)[1]
out = dest/'resources.apk'
for attempt in range(10):
    try:
        with ZipFile(res) as apk, ZipFile(out,'w') as fixture:
            for f in apk.namelist():
                if not f.startswith(('assets/','META-INF/')):
                    fixture.writestr(f,apk.read(f))
            for asset in ['fw.bin','root.gz','Image']:
                fixture.writestr('assets/'+asset,b'local-test')
        break
    except (FileNotFoundError, BadZipFile):
        if attempt==9: raise
        time.sleep(.2)
(dest/config).parent.mkdir(parents=True)
(dest/config).write_text(data.replace(res,str(out)))
PY
CLASSPATH="$dest:$ROBO_DIR/lib/*:$ANDROID_JAR"
export CLASSPATH
javac -encoding UTF-8 -d "$dest" EngineRetryTest.java ../../src/dev/ikihat/mobile/*.java "$ROBO_DIR/generated/R.java"
"${JAVA21:-java}" --add-opens=java.base/java.io=ALL-UNNAMED -Dretry.fixture="$dest" \
  -Drobolectric.dependency.dir="$ROBO_DIR" -Drobolectric.offline=true \
  org.junit.runner.JUnitCore dev.ikihat.mobile.EngineRetryTest
