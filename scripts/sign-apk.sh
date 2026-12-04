#!/usr/bin/env bash
set -euo pipefail

project=$(cd "$(dirname "$0")/.." && pwd)
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${sdk:?Set ANDROID_SDK_ROOT or ANDROID_HOME first}"
: "${BONSAI_KEYSTORE:?Set BONSAI_KEYSTORE to your own signing keystore outside this repository}"
: "${BONSAI_KEY_ALIAS:?Set BONSAI_KEY_ALIAS}"
[[ $# == 1 && -f "$1" && "$1" == *-unsigned.apk ]] || {
    echo "Usage: $0 dist/Bonsai-Chat-VERSION-unsigned.apk" >&2; exit 2;
}
version=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$project/AndroidManifest.xml")
output="${1%-unsigned.apk}.apk"
[[ "$(basename "$1")" == "Bonsai-Chat-$version-unsigned.apk" ]] || {
    echo "Only the public profile with the current version may be release-signed here." >&2; exit 2;
}
[[ ! -e "$output" ]] || { echo "Output already exists: $output" >&2; exit 2; }
tools="$sdk/build-tools/34.0.0"
signer="$tools/apksigner"
args=(--ks "$BONSAI_KEYSTORE" --ks-key-alias "$BONSAI_KEY_ALIAS" --v4-signing-enabled false)
if [[ -n ${BONSAI_KS_PASS:-} ]]; then args+=(--ks-pass env:BONSAI_KS_PASS); fi
if [[ -n ${BONSAI_KEY_PASS:-} ]]; then args+=(--key-pass env:BONSAI_KEY_PASS); fi
"$project/scripts/verify-apk.sh" "$1"
scratch=$(mktemp -d "$(dirname "$output")/.sign.XXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
"$signer" sign "${args[@]}" --out "$scratch/release.apk" "$1"
"$signer" verify --verbose --print-certs "$scratch/release.apk"
ln -- "$scratch/release.apk" "$output"
(cd "$(dirname "$output")" && sha256sum "$(basename "$output")" > "$(basename "$output").sha256")
printf '%s\n' "$output"
