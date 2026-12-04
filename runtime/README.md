# Native runtime

The standard build uses the Android ARM64 Snapdragon runtime from llama.cpp b12774. It downloads the official binary archive and verifies the archive and its eleven selected libraries. Ten libraries, including Hexagon v81, go into the APK directly. [Upstream release](https://github.com/ggml-org/llama.cpp/releases/tag/b12774) · [Input hashes](upstream.sha256)

The build extracts the pinned source archive, applies the Bonsai graph patch, and compiles `libllama.so` against the same GGML libraries. Both packaging and APK verification check its SHA-256 alongside the ten upstream libraries. [Graph patch](../native/graph/bonsai-ffn.patch) · [Builder](../scripts/build-graph.sh) · [Public APK library hashes](public.sha256)

The optional `--local-runtime` profile consumes an existing `runtime/local/` directory and its historical manifest. This profile hides the compute-mode selector. [Build instructions](../docs/BUILD.en.md)
