#!/usr/bin/env bash
# Verify the public release payload, before or after signing.
set -euo pipefail
export LC_ALL=C

project=$(cd "$(dirname "$0")/.." && pwd)
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${sdk:?Set ANDROID_SDK_ROOT or ANDROID_HOME first}"
if [[ $# != 1 || ! -f "$1" ]]; then
    echo "Usage: $0 path/to/Bonsai-Chat.apk" >&2; exit 2
fi
apk=$1
tools="$sdk/build-tools/34.0.0"
manifest="$project/AndroidManifest.xml"
runtime="$project/runtime/upstream.sha256"
unzip -tq "$apk"
"$tools/zipalign" -c -p 4 "$apk"
badging=$("$tools/aapt2" dump badging "$apk")
version=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$manifest")
code=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$manifest")
min_api=$(sed -n 's/.*android:minSdkVersion="\([0-9]*\)".*/\1/p' "$manifest")
if ! grep -Fq "package: name='dev.bonsai.chat.noroot' versionCode='$code' versionName='$version'" <<< "$badging" ||
   ! grep -Fxq "sdkVersion:'$min_api'" <<< "$badging" ||
   ! grep -Fq "launchable-activity: name='dev.bonsai.chat.ChatActivity'" <<< "$badging"; then
    echo "Packaged manifest does not describe the expected Bonsai Chat release." >&2; exit 1
fi

scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
unzip -Z1 "$apk" > "$scratch/entries"
grep -Fxq classes.dex "$scratch/entries"
echo lib/arm64-v8a/libbonsai_runner.so > "$scratch/expected"
while read -r hash file; do
    case "$file" in
        libggml-htp-v81.so) entry="assets/$file" ;;
        *) entry="lib/arm64-v8a/$file" ;;
    esac
    echo "$entry" >> "$scratch/expected"
    actual=$(unzip -p "$apk" "$entry" | sha256sum)
    if [[ "${actual%% *}" != "$hash" ]]; then
        echo "Public runtime SHA-256 mismatch: $entry" >&2; exit 1
    fi
done < "$runtime"
grep -E '\.so$' "$scratch/entries" | sort > "$scratch/actual"
sort "$scratch/expected" -o "$scratch/expected"
diff -u "$scratch/expected" "$scratch/actual"
for file in "$project"/licenses/*; do
    grep -Fxq "assets/licenses/${file##*/}" "$scratch/entries"
done
grep -Fxq assets/licenses/Bonsai-Chat-MIT.txt "$scratch/entries"
grep -Fxq assets/licenses/THIRD_PARTY_NOTICES.md "$scratch/entries"
echo "Verified Bonsai Chat $version (API $min_api+), public runtime and license files."
