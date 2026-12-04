#!/usr/bin/env bash
set -euo pipefail

project=$(cd "$(dirname "$0")/.." && pwd)
destination="$project/runtime/upstream"
manifest="$project/runtime/upstream.sha256"
url=https://github.com/ggml-org/llama.cpp/releases/download/b12774/llama-b12774-bin-android-arm64-snapdragon.tar.gz
expected=c427838328f64e87c83752c6d60b67db73e0055b4c54004219070a9e81084e43

if [[ -d "$destination" ]] && [[ -n $(find "$destination/." -mindepth 1 -maxdepth 1 -print -quit) ]]; then
    if (cd "$destination" && sha256sum --check --status "$manifest" 2>/dev/null); then
        printf '%s\n' "$destination"
        exit 0
    fi
    echo "Runtime is present but failed verification. Move it out of $destination and retry." >&2
    exit 1
fi

scratch=$(mktemp -d)
staged=$(mktemp -d "$project/runtime/.upstream.XXXXXX")
trap 'rm -rf -- "$scratch" "$staged"' EXIT
archive="$scratch/llama-snapdragon.tar.gz"
if [[ -n ${BONSAI_RUNTIME_ARCHIVE:-} ]]; then
    cp -- "$BONSAI_RUNTIME_ARCHIVE" "$archive"
else
    curl --fail --show-error --silent --location --retry 2 --max-time 240 "$url" -o "$archive"
fi
if ! printf '%s  %s\n' "$expected" "$archive" | sha256sum --check --status; then
    echo "The llama.cpp release archive does not match the pinned SHA-256." >&2; exit 1
fi
members=()
while read -r hash file; do
    members+=("llama-b12774/lib/$file")
done < "$manifest"
tar -xzf "$archive" -C "$staged" --strip-components=2 -- "${members[@]}"
(cd "$staged" && sha256sum --check "$manifest")
# Commit a complete directory on the same filesystem. A concurrent builder
# may already have published the same verified cache.
if ! mv -T -- "$staged" "$destination" 2>/dev/null; then
    if ! (cd "$destination" && sha256sum --check --status "$manifest"); then
        echo "Unable to install verified runtime at $destination." >&2; exit 1
    fi
fi
printf '%s\n' "$destination"
