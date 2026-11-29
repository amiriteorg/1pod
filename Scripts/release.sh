#!/bin/sh
# Archives a signed 1Pod build, stamped with the date, and uploads it to App Store Connect.
#
#   ONEPOD_TEAM=XXXXXXXXXX Scripts/release.sh              archive and upload
#   ONEPOD_TEAM=XXXXXXXXXX Scripts/release.sh --no-upload  archive only
#
# The build number is the local date and time, YYYYMMDD.HHMM, so every build says when it
# was made and a later one always sorts higher. Set ONEPOD_BUILD to choose one by hand.
# The team id is read from the environment on purpose. It does not belong in the project file.
# Xcode has to be signed in to that team. The app record has to exist in App Store Connect.
set -eu

ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
: "${ONEPOD_TEAM:?Set ONEPOD_TEAM to your Apple developer team id.}"
UPLOAD=yes
[ "${1:-}" = "--no-upload" ] && UPLOAD=no

BUILD=${ONEPOD_BUILD:-$(date +%Y%m%d.%H%M)}
WORK=${ONEPOD_WORK:-$(mktemp -d)}
ARCHIVE="$WORK/1Pod.xcarchive"

echo "release: checks"
"$ROOT/Scripts/verify.sh" > "$WORK/verify.log" 2>&1 || { tail -20 "$WORK/verify.log"; echo "release: verify.sh failed"; exit 1; }
python3 "$ROOT/Scripts/check-native-design.py" > "$WORK/design.log" 2>&1 || { tail -20 "$WORK/design.log"; echo "release: design check failed"; exit 1; }

echo "release: archiving build $BUILD"
xcodebuild archive \
  -project "$ROOT/iOS/1Pod.xcodeproj" -scheme 1Pod -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath "$ARCHIVE" -derivedDataPath "$WORK/DerivedData" \
  DEVELOPMENT_TEAM="$ONEPOD_TEAM" CODE_SIGN_STYLE=Automatic CURRENT_PROJECT_VERSION="$BUILD" \
  -allowProvisioningUpdates > "$WORK/archive.log" 2>&1 || { grep -E "error:" "$WORK/archive.log" | head -20; echo "release: archive failed, see $WORK/archive.log"; exit 1; }

VERSION=$(/usr/libexec/PlistBuddy -c "Print :ApplicationProperties:CFBundleShortVersionString" "$ARCHIVE/Info.plist")
STAMPED=$(/usr/libexec/PlistBuddy -c "Print :ApplicationProperties:CFBundleVersion" "$ARCHIVE/Info.plist")
[ "$STAMPED" = "$BUILD" ] || { echo "release: the archive says build $STAMPED, expected $BUILD"; exit 1; }

# Keep it where Xcode's Organizer lists it.
KEEP="$HOME/Library/Developer/Xcode/Archives/$(date +%Y-%m-%d)"
mkdir -p "$KEEP"
rm -rf "$KEEP/1Pod $VERSION ($BUILD).xcarchive"
cp -R "$ARCHIVE" "$KEEP/1Pod $VERSION ($BUILD).xcarchive"

if [ "$UPLOAD" = no ]; then
  echo "release: archived 1Pod $VERSION ($BUILD), not uploaded"
  exit 0
fi

cat > "$WORK/export.plist" << PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>method</key>
	<string>app-store-connect</string>
	<key>destination</key>
	<string>upload</string>
	<key>teamID</key>
	<string>$ONEPOD_TEAM</string>
	<key>signingStyle</key>
	<string>automatic</string>
	<key>uploadSymbols</key>
	<true/>
	<key>manageAppVersionAndBuildNumber</key>
	<false/>
</dict>
</plist>
PLIST

echo "release: uploading"
xcodebuild -exportArchive -archivePath "$ARCHIVE" -exportOptionsPlist "$WORK/export.plist" \
  -exportPath "$WORK/export" -allowProvisioningUpdates > "$WORK/export.log" 2>&1 || { grep -iE "error" "$WORK/export.log" | head -20; echo "release: upload failed, see $WORK/export.log"; exit 1; }
grep -q "Upload succeeded" "$WORK/export.log" || { echo "release: no upload confirmation, see $WORK/export.log"; exit 1; }
echo "release: uploaded 1Pod $VERSION ($BUILD)"
