#!/bin/bash
# Build a signed release APK, check it, publish it to the download page, and make a
# GitHub release with it attached.
#
#   RELEASE_NOTES="what changed" ./build_release.sh
#   GITHUB_ONLY=1 RELEASE_NOTES="what changed" ./build_release.sh   # just the GitHub release
#   GITHUB_RELEASE=0 ./build_release.sh                              # skip the GitHub release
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

OUT="dist/Pulse-$VERSION_NAME-$VERSION_CODE.apk"
# GITHUB_ONLY=1: the APK is already built and on the download page, only make the GitHub release.
if [ "${GITHUB_ONLY:-0}" != "1" ]; then
./gradlew testReleaseUnitTest assembleRelease --no-daemon -Dorg.gradle.parallel=false --console=plain -q

APK=app/build/outputs/apk/release/app-release.apk
mkdir -p dist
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
fi
[ -f "$OUT" ] || { echo "$OUT missing" >&2; exit 1; }

# A GitHub release with the APK attached, so anyone can install it from the repo.
# Only from a commit that is already on GitHub, so the release matches public code.
INSTALL_NOTE="Install: open this page on your Android phone, download the .apk under Assets and open it. Android will ask you to allow installs from your browser the first time."
SCREENSHOT='<img src="https://raw.githubusercontent.com/kevroy314/pulse/main/docs/screenshot.png" alt="Pulse measuring a heart rate" width="320">'
if [ "${GITHUB_RELEASE:-1}" = "0" ]; then
    echo "GitHub release skipped (GITHUB_RELEASE=0)"
elif ! git diff --quiet HEAD -- || [ -n "$(git log origin/main..HEAD --oneline 2>/dev/null)" ]; then
    echo "GitHub release skipped: commit and push first, then run: GITHUB_ONLY=1 ./build_release.sh" >&2
elif gh release view "v$VERSION_NAME" >/dev/null 2>&1; then
    echo "GitHub release v$VERSION_NAME already exists: bump the version for a new one"
else
    gh release create "v$VERSION_NAME" "$OUT" \
        --target "$(git rev-parse HEAD)" \
        --title "Pulse $VERSION_NAME" \
        --notes "${RELEASE_NOTES:-}"$'\n\n'"$INSTALL_NOTE"$'\n\n'"$SCREENSHOT"
fi
