# Bonsai Chat

[Русский](README.md) · **English**

Bonsai Chat runs Ternary Bonsai 2.5 27B on an Android phone. You can chat offline without root or a cloud account. The app uses llama.cpp on Qualcomm Hexagon with `xhigh` reasoning. Add the optional image projector to ask questions about a photo. The interface is in Russian. The steps below include the labels you will see on screen.

## Will it run on my phone?

The public build targets **Android 14+ (API 34), ARM64 and Snapdragon with Hexagon v81**. The app needs access to the device's FastRPC and OpenCL libraries. An Android version or Snapdragon brand name alone is insufficient to establish compatibility. [Upstream Snapdragon build settings](https://github.com/ggml-org/llama.cpp/blob/b12774/docs/backend/snapdragon/CMakeUserPresets.json)

On a **Motorola Edge 70 Max (SM8845, Android 17)**, an earlier 1.9 build with an experimental runtime allocated a **65,536-token window** with both F16 and Q8_0 caches. Each run processed a 62-token prompt and generated 49 tokens. This checked allocation and a short generation. The public **1.10** APK with the official b12774 runtime was also tested on this phone at **24,576** with F16 and `xhigh`. On one short question, median decode throughput across three warm runs was **6.88 tokens/s**, versus **6.69** on 1.9. End-to-end time was nearly identical at **7.61 s and 7.62 s**, respectively. [Request and measurements](docs/benchmarks/motorola-1.10.json)

## First conversation

1. **Install the signed APK** over your previous version to keep your chats and selected files. [Download Bonsai Chat 1.11 for Android](https://github.com/kukelivan/Bonsai-Chat/releases/download/v1.11/Bonsai-Chat-1.11.apk) · [Build and sign](docs/BUILD.en.md)
2. Open **Файлы → Основной GGUF** (Files → Main GGUF). Tap **Выбрать файл на телефоне** to pick an existing file. To download it, choose **Скачать с Hugging Face → Официальный файл Bonsai 2.5 → Скачать**. Once finished, tap **Использовать** (Use). **Показать загрузку Hugging Face** reopens the download status.
3. Keep the **24,576-token** default and tap **Загрузить** (Load). When **Hexagon · обычный режим** appears, send your first message. **Выгрузить** (Unload) releases engine memory and leaves the GGUF on the phone.
4. **For photos**, unload the model, open **Файлы → Проектор изображений** and select the projector. Load the model, tap **+** beside the message field and ask about the photo. The first image request restarts the engine with the projector attached.

| Manual download | When you need it |
| --- | --- |
| [Main Q2_0 model · about 7.7 GB](https://huggingface.co/prism-ml/Ternary-Bonsai-2.5-27B-GGUF/resolve/28a7093cc25bc151cc2b284c5570f12ce343fdcf/Ternary-Bonsai-2.5-27B-Q2_0.gguf?download=true) | Required for text and images. Choose the standard Q2_0 file. |
| [Q8_0 projector · about 630 MB](https://huggingface.co/prism-ml/Ternary-Bonsai-2.5-27B-GGUF/resolve/28a7093cc25bc151cc2b284c5570f12ce343fdcf/Ternary-Bonsai-2.5-27B-mmproj-Q8_0.gguf?download=true) | Adds image input. The main model alone is enough for text. |

The downloader saves files in **Downloads/Bonsai-HF**. Some Android document providers require the engine to make a temporary copy. Allow extra storage for a second copy in that case. Checksums are available for manual verification. [GGUF SHA-256](docs/MODELS.sha256) · [Model card](https://huggingface.co/prism-ml/Ternary-Bonsai-2.5-27B-GGUF)

## Using the chat

- **Speed.** Open **Окно → Настроить → Вычисления Bonsai при генерации**. Full compute is the default. Text chat can skip 12, 24 or 36 FFNs, use 32, 24, 16 or 12 blocks, or skip additional FFNs at depth 12. Unload and reload the model after changing the setting. Approximate modes can substantially reduce answer quality. Image sessions use full compute.
- **Responses.** Expand or collapse reasoning, copy a whole reply or a code block, and see the token count, elapsed time and generation speed below a reply. The chat follows streaming output while you are at the bottom.
- **History and tools.** **Чаты** (Chats) stores conversations on the device. Under **Функции** (Tools), enable the calculator, unit converter, local date and time, text statistics, battery status or chat search individually.
- **Memory.** Tap **Окно … · Настроить** (Context settings). F16 offers windows from 24,576 to 65,536. **Экономия памяти** (Memory saver) switches the KV cache to Q8_0 and adds 81,920, 98,304 and 114,688. Unload and reload to apply a window or cache change. Presets above 65,536 still need on-device verification.
- **Long conversations.** **Автосжатие истории** (History compression) selects excerpts from earlier text turns as the chat approaches its limit. The originals stay in local history. Details outside the excerpts may drop out of the next answer.
- **Background use.** On Android 15+, **Работа в фоне** keeps a notification visible while the model or API is active, with notification permission. Android can still stop the process under severe memory pressure.

## Local API

Open **API**. Enable **Только этот телефон** (This phone only) for a client on the phone, or leave it off to connect from a computer on a trusted Wi-Fi/Ethernet network. Tap **Запустить** (Start), then **Копировать URL** (Copy URL). The server accepts text Chat Completions over HTTP without an API key. Enable network access only for clients you trust.

Run this example in a terminal **on the phone** with the default port. On another device, use the URL copied from the app.

```bash
base_url='http://127.0.0.1:8080/v1'
curl -N "$base_url/chat/completions" \
  -H 'Content-Type: application/json' \
  -d '{"model":"bonsai","messages":[{"role":"user","content":"Why can we see the Moon during the day?"}],"stream":true}'
```

For HTTP `503`, wait for the model to finish loading in the app. If the engine stops, open **Логи** (Logs) and check the Hexagon messages. [API reference and examples](docs/API.en.md) · [Data on the phone](docs/PRIVACY.en.md)

## Build from source

On Linux x86_64, install JDK 17, Android SDK Platform 34, Build Tools 34.0.0 and NDK 30.0.16248370. Run the following commands from the repository root.

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
sdkmanager --install 'platforms;android-34' 'build-tools;34.0.0' 'ndk;30.0.16248370' 'cmake;3.22.1'
./build-apk.sh
```

The output is `dist/Bonsai-Chat-1.11-unsigned.apk`. The script verifies the pinned b12774 inputs and builds the graph library with the Bonsai patch. Model weights are a separate download. [Build and signing guide](docs/BUILD.en.md) · [App source](src/dev/bonsai/chat/) · [JNI wrapper](native/runner.cpp)

## License

The original Bonsai Chat code is MIT-licensed. PrismML distributes the model under Apache 2.0. The dependency notices cover llama.cpp, the Markdown parser and other bundled components. [MIT](LICENSE) · [Third-party notices and sources](THIRD_PARTY_NOTICES.md)
