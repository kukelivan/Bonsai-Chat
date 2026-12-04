#!/usr/bin/env bash
# Build the b12774 graph library against the verified Snapdragon GGML ABI.
set -euo pipefail
export LC_ALL=C SOURCE_DATE_EPOCH=0
project=$(cd "$(dirname "$0")/.." && pwd)
work=${1:?empty graph build directory}
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK is required}}
ndk=${ANDROID_NDK_ROOT:-$sdk/ndk/30.0.16248370}
cmake="$sdk/cmake/3.22.1/bin"
archive=${BONSAI_LLAMA_SOURCE_ARCHIVE:-$work/llama.tar.gz}
url=https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/b12774
digest=615a08fa4154fbc8febdb470b33d8aa48111bc8651aba95f457e7e6cc32f7aaf
jobs=${CMAKE_BUILD_PARALLEL_LEVEL:-4}
mkdir -p "$work/src"
if [[ -z ${BONSAI_LLAMA_SOURCE_ARCHIVE:-} ]]; then
    curl --fail --location --silent --show-error --retry 2 --max-time 240 "$url" -o "$archive"
fi
printf '%s  %s\n' "$digest" "$archive" | sha256sum --check
tar -xzf "$archive" --strip-components=1 -C "$work/src"
patch --batch --fuzz=0 -p1 -d "$work/src" < "$project/native/graph/bonsai-ffn.patch"
cp "$project/native/graph/CMakeLists.txt" "$work/src/CMakeLists.txt"
"$cmake/cmake" -S "$work/src" -B "$work/native" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$cmake/ninja" \
    -DLLAMA_SRC="$work/src" -DPUBLIC_RUNTIME="$project/runtime/upstream" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-34 -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release
"$cmake/cmake" --build "$work/native" --target llama --parallel "$jobs"
