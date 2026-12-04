#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C TZ=UTC
umask 022

project=$(cd "$(dirname "$0")" && pwd)
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${sdk:?Set ANDROID_SDK_ROOT or ANDROID_HOME to your Android SDK folder}"
tools="$sdk/build-tools/34.0.0"
ndk=${ANDROID_NDK_ROOT:-$sdk/ndk/30.0.16248370}
android_jar="$sdk/platforms/android-34/android.jar"
javac=${JAVA_HOME:+$JAVA_HOME/bin/}javac
version=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$project/AndroidManifest.xml")
[[ "$version" =~ ^[0-9]+(\.[0-9]+)+$ ]]

min_api=$(sed -n 's/.*android:minSdkVersion="\([0-9]*\)".*/\1/p' "$project/AndroidManifest.xml")
[[ "$min_api" =~ ^[0-9]+$ && "$min_api" -ge 34 ]] || {
    echo "The pinned Snapdragon runtime requires Android API 34 or newer." >&2; exit 1;
}
compiler="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android${min_api}-clang++"

if [[ $# == 0 ]]; then
    profile=upstream; suffix=""
elif [[ $# == 1 && "$1" == "--local-runtime" ]]; then
    profile=local; suffix="-local"
else
    echo "Usage: $0 [--local-runtime]" >&2; exit 2
fi
if ! grep -Fxq 'Pkg.Revision = 30.0.16248370' "$ndk/source.properties"; then
    echo "Use Android NDK 30.0.16248370. Check ANDROID_NDK_ROOT or install it in the Android SDK." >&2; exit 1
fi
for executable in "$tools/aapt2" "$tools/d8" "$tools/zipalign" "$compiler"; do
    [[ -x "$executable" ]] || { echo "Tool missing: $executable" >&2; exit 1; }
done
[[ -f "$android_jar" ]] || { echo "Android SDK Platform 34 is required." >&2; exit 1; }
runtime="$project/runtime/$profile"
manifest="$project/runtime/$profile.sha256"
if [[ "$profile" == upstream ]]; then "$project/scripts/fetch-runtime.sh"; fi
(cd "$runtime" && sha256sum --check "$manifest")
(cd "$project/vendor" && sha256sum --check SHA256SUMS)
mkdir -p "$project/build" "$project/dist"
out=$(mktemp -d "$project/build/apk.XXXXXX")
trap 'rm -rf -- "$out"' EXIT
assets="$out/assets"
native="$out/package/lib/arm64-v8a"
mkdir -p "$native" "$assets/licenses" "$out/classes" "$out/dex"
speed_modes=false
if [[ "$profile" == upstream ]]; then
    "$project/scripts/build-graph.sh" "$out/graph"
    manifest="$project/runtime/public.sha256"
    speed_modes=true
fi
printf 'package dev.bonsai.chat; final class BuildProfile { static final boolean SPEED_MODES = %s; }\n' \
    "$speed_modes" > "$out/BuildProfile.java"

cp "$project/LICENSE" "$assets/licenses/Bonsai-Chat-MIT.txt"
cp "$project/THIRD_PARTY_NOTICES.md" "$assets/licenses/"
cp "$project/licenses/"* "$assets/licenses/"
while read -r hash file; do
    source_lib="$runtime/$file"
    if [[ "$speed_modes" == true && "$file" == libllama.so ]]; then
        source_lib="$out/graph/native/llama/libllama.so"
    fi
    printf '%s  %s\n' "$hash" "$source_lib" | sha256sum --check --status
    case "$file" in
        libggml-htp-v81.so) install -m 0644 "$source_lib" "$assets/$file" ;;
        *.so) install -m 0644 "$source_lib" "$native/$file" ;;
    esac
done < "$manifest"
"$compiler" -std=c++17 -O2 -shared -fPIC -static-libstdc++ \
    "$project/native/runner.cpp" -L"$runtime" -lllama-server-impl -lggml \
    -Wl,--allow-shlib-undefined -Wl,--strip-debug -Wl,-soname,libbonsai_runner.so -o "$native/libbonsai_runner.so"
markdown=()
while read -r hash file; do
    markdown+=("$project/vendor/$file")
done < "$project/vendor/SHA256SUMS"
markdown_cp=$(IFS=:; echo "${markdown[*]}")
"$javac" -encoding UTF-8 --release 8 -cp "$android_jar:$markdown_cp" \
    -d "$out/classes" "$project"/src/dev/bonsai/chat/*.java "$out/BuildProfile.java"
"$tools/d8" --min-api "$min_api" --lib "$android_jar" --output "$out/dex" \
    "$out"/classes/dev/bonsai/chat/*.class "${markdown[@]}"
"$tools/aapt2" compile --dir "$project/res" -o "$out/resources.zip"
"$tools/aapt2" link "$out/resources.zip" -I "$android_jar" --manifest "$project/AndroidManifest.xml" \
    -A "$assets" -o "$out/unaligned.apk"
# The ZIP DOS timestamp has a lower bound of 1980. Use a fixed UTC value
# and a sorted shell glob so clean builds agree across checkouts.
touch -d '1980-01-01 00:00:00 UTC' "$out/dex/classes.dex" "$native"/*.so
(cd "$out/dex" && zip -X -q -0 "$out/unaligned.apk" classes.dex)
(cd "$out/package" && zip -X -q -1 "$out/unaligned.apk" lib/arm64-v8a/*.so)
artifact="Bonsai-Chat-$version$suffix-unsigned.apk"
"$tools/zipalign" -f -p 4 "$out/unaligned.apk" "$out/$artifact"
mv -- "$out/$artifact" "$project/dist/$artifact"
(cd "$project/dist" && sha256sum "$artifact" > "$artifact.sha256")
printf '%s\n' "$project/dist/$artifact"
