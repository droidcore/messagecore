#!/bin/sh
# Builds and signs the release files. Usage: release.sh KEY_FOLDER
# KEY_FOLDER holds app.pk8 and app.x509.pem, the DroidCore app key. It must stay outside this project.
set -eu
cd "$(dirname "$0")"
keys=$1
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)
version=$(sed -n 's/.*versionName = "\(.*\)"/\1/p' app/build.gradle.kts)
./gradlew -q :app:assembleRelease
rm -rf dist && mkdir dist
for apk in app/build/outputs/apk/release/app-*-release-unsigned.apk; do
    abi=$(basename "$apk" -release-unsigned.apk); abi=${abi#app-}
    out=dist/DroidCoreMessages-v$version-$abi.apk
    "$tools/zipalign" -P 16 -f 4 "$apk" "$out"
    "$tools/apksigner" sign --key "$keys/app.pk8" --cert "$keys/app.x509.pem" --v4-signing-enabled false "$out"
    "$tools/apksigner" verify --print-certs "$out" | sed -n 's/.*certificate SHA-256 digest: //p'
done
cd dist && sha256sum *.apk > SHA256SUMS && cat SHA256SUMS
