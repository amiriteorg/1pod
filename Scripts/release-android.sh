#!/bin/sh
# Builds 1Pod for Android, signs it with the release key, checks it, and puts it on the site:
# Site/android/1Pod-<version>.apk, with its size and SHA-256 written into Site/android.html.
# It does not deploy. After it, review the diff, commit, and deploy the site as usual.
#
# The key is ~/.android-signing/1pod/release.p12, outside the repository. Its password is in the
# Mac's Keychain as "1Pod Android release key". See Release/Android.md.
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
KEYSTORE="${ONEPOD_ANDROID_KEYSTORE:-$HOME/.android-signing/1pod/release.p12}"
# The certificate every release is signed with. A different one would not install over 1.0.
EXPECTED_CERT="0f36126f9712ffff3ee8456daa1d3818befcbe2b196ee37f77a583d6caa4aecb"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BUILD_TOOLS=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)

[ -f "$KEYSTORE" ] || { echo "No release key at $KEYSTORE" >&2; exit 1; }
ONEPOD_ANDROID_KEY_PASSWORD=$(security find-generic-password -s "1Pod Android release key" -a release -w) || {
  echo "The Keychain has no \"1Pod Android release key\"." >&2; exit 1; }
export ONEPOD_ANDROID_KEYSTORE="$KEYSTORE" ONEPOD_ANDROID_KEY_PASSWORD

cd "$ROOT/Android"
./gradlew --quiet :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
unset ONEPOD_ANDROID_KEY_PASSWORD
cd "$ROOT"
python3 Scripts/check-native-design.py

APK=Android/app/build/outputs/apk/release/app-release.apk
[ -f "$APK" ] || { echo "No signed APK at $APK" >&2; exit 1; }
CERT=$("$BUILD_TOOLS/apksigner" verify --print-certs "$APK" | awk -F': ' '/certificate SHA-256 digest/ {print $NF; exit}')
[ "$CERT" = "$EXPECTED_CERT" ] || { echo "Signed with $CERT, expected $EXPECTED_CERT" >&2; exit 1; }
"$BUILD_TOOLS/apksigner" verify --verbose "$APK" | grep -E '^Verified using v[23] scheme.*true' >/dev/null || {
  echo "The APK is not signed with the v2 or v3 scheme." >&2; exit 1; }

# Nothing an Android 10 phone runs may touch a class it does not have (1.0 crashed there).
python3 Scripts/check-android-api-guards.py "$APK" Android/app/build/outputs/mapping/release/mapping.txt

VERSION=$("$BUILD_TOOLS/aapt2" dump badging "$APK" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)
PACKAGE=$("$BUILD_TOOLS/aapt2" dump badging "$APK" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
[ "$PACKAGE" = "app.onepod.player" ] || { echo "Unexpected package $PACKAGE" >&2; exit 1; }
NAME="1Pod-$VERSION.apk"

mkdir -p Site/android
# One version on the site at a time.
for old in Site/android/*.apk; do
  [ -e "$old" ] || continue
  [ "$old" = "Site/android/$NAME" ] && continue
  rm -f "$old"
done
cp "$APK" "Site/android/$NAME"
SUM=$(shasum -a 256 "Site/android/$NAME" | cut -d' ' -f1)
MB=$(( ( $(stat -f %z "Site/android/$NAME") + 524288 ) / 1048576 ))

python3 - "$NAME" "$VERSION" "$MB" "$SUM" <<'PY'
import re, sys
name, version, mb, digest = sys.argv[1:]
path = "Site/android.html"
page = open(path, encoding="utf-8").read()
block = f'''<!--apk-->
<nav class="menu" aria-label="Download">
  <ul>
    <li><a href="android/{name}" download>Download 1Pod {version} <small>{mb} MB</small></a></li>
  </ul>
</nav>
<p>For Android 10 or later. The file's SHA-256 is <code>{digest}</code>.</p>
<!--/apk-->'''
page, count = re.subn(r"<!--apk-->.*?<!--/apk-->", block, page, flags=re.S)
if count != 1:
    sys.exit("Site/android.html has no <!--apk--> block")
open(path, "w", encoding="utf-8").write(page)
PY

echo "1Pod $VERSION for Android: Site/android/$NAME, $MB MB, SHA-256 $SUM"
echo "Signed by $CERT"
echo "Next: review the diff, commit, then deploy the site (see Release/Android.md)."
