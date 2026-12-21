#!/bin/bash
# Build a signed release APK, check it, and publish it to the download page.
#
#   RELEASE_NOTES="what changed" ./build_release.sh
#
# Bump versionCode/versionName in app/build.gradle.kts first: phones only offer an
# update when versionCode goes up.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME=${JAVA_HOME:-/home/kevin/.sdkman/candidates/java/current}
export PATH="$JAVA_HOME/bin:$PATH"
SDK=$(grep -oP '^sdk.dir=\K.*' local.properties 2>/dev/null || echo "${ANDROID_HOME:-$HOME/android-sdk}")
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)

[ -f keystore.properties ] || { echo "keystore.properties missing: see keystore.properties.example" >&2; exit 1; }

VERSION_NAME=$(grep -oP 'versionName\s*=\s*"\K[^"]+' app/build.gradle.kts | head -1)
VERSION_CODE=$(grep -oP 'versionCode\s*=\s*\K[0-9]+' app/build.gradle.kts | head -1)
echo "Building Pulse $VERSION_NAME (build $VERSION_CODE)"

./gradlew testReleaseUnitTest assembleRelease --no-daemon -Dorg.gradle.parallel=false --console=plain -q

APK=app/build/outputs/apk/release/app-release.apk
mkdir -p dist
OUT="dist/Pulse-$VERSION_NAME-$VERSION_CODE.apk"
cp "$APK" "$OUT"

# Signed with the release key, not the debug one.
"$BT/apksigner" verify --print-certs "$OUT" | grep -E "Signer #1 certificate DN" 
"$BT/apksigner" verify --print-certs "$OUT" | grep -q "CN=Pulse" || { echo "not signed with the Pulse release key" >&2; exit 1; }

# The promise in the README: camera only, no network.
PERMS=$("$BT/aapt2" dump permissions "$OUT")
echo "$PERMS"
if echo "$PERMS" | grep -qiE "INTERNET|ACCESS_NETWORK_STATE"; then
    echo "release APK asks for network access: refusing to publish" >&2
    exit 1
fi

python3 tools/publish_release.py "$OUT" "$VERSION_NAME" "$VERSION_CODE" "${RELEASE_NOTES:-}"
