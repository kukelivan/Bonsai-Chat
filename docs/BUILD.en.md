# Build, sign and install Bonsai Chat

[Русский](BUILD.md) · [Bonsai Chat](../README.en.md)

The build runs on Linux x86_64 using Bash, JDK 17, Android SDK command-line tools, GNU coreutils, curl, tar, patch, zip and unzip. It compiles Java and the JNI wrapper directly. Gradle and the Qualcomm SDK are unnecessary for this build.

## Build the public APK

Set the two paths to your installations. Make sure `sdkmanager` from the Android command-line tools is on your PATH.

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk
sdkmanager --licenses
sdkmanager --install 'platforms;android-34' 'build-tools;34.0.0' 'ndk;30.0.16248370' 'cmake;3.22.1'
./build-apk.sh
./scripts/verify-apk.sh dist/Bonsai-Chat-1.11-unsigned.apk
```

The output is an unsigned APK and its SHA-256 in `dist/`. The builder verifies the b12774 Snapdragon release, reuses ten of its libraries and compiles the patched `libllama.so` using SDK CMake 3.22.1 and NDK 30.0.16248370. For offline builds, set `BONSAI_RUNTIME_ARCHIVE` to the official binary archive and `BONSAI_LLAMA_SOURCE_ARCHIVE` to the b12774 source archive. Set `CMAKE_BUILD_PARALLEL_LEVEL` to change the default of four build jobs. [Android SDK Manager](https://developer.android.com/tools/sdkmanager) · [llama.cpp b12774](https://github.com/ggml-org/llama.cpp/releases/tag/b12774) · [Runtime profiles](../runtime/README.md)

## Sign and install

Use the same private key for every release of this app. If you already distribute the package, use your existing keystore. For a first installation, generate a keystore once in a private directory you control and keep a backup. Run the commands below from the project root.

```bash
keytool -genkeypair -v -keystore /private/path/bonsai-release.jks -alias bonsai -keyalg RSA -keysize 3072 -validity 10000
export BONSAI_KEYSTORE=/private/path/bonsai-release.jks
export BONSAI_KEY_ALIAS=bonsai
./scripts/sign-apk.sh dist/Bonsai-Chat-1.11-unsigned.apk
(cd dist && sha256sum --check Bonsai-Chat-1.11.apk.sha256)
```

The signing tool prompts for passwords, verifies the signature and produces `dist/Bonsai-Chat-1.11.apk`. Transfer this signed APK to the phone and open it. With USB debugging enabled and Android Platform Tools installed, you can install it from a terminal.

```bash
adb install -r dist/Bonsai-Chat-1.11.apk
```

Android will reject an update if its signature differs from the installed package (`dev.bonsai.chat.noroot`). Uninstalling the previous app deletes its private chat history. [Android APK signing](https://developer.android.com/tools/apksigner)

## What to check on a device

1. Load the regular Q2_0 model at 24,576 and generate one complete response. Check the native engine log for actual HTP0 initialization and offload.
2. Select the Q8_0 projector and send a photo in a new chat. Check streaming with the API example.
3. On Android 15+, enable background mode, grant notification permission and make a short API request after returning to the home screen.
4. For a larger context, record the KV format, allocated window, actual prompt and output lengths, and the finish reason. An allocated window alone does not establish that it can be filled.

The public runtime differs from the experimental runtime used in the earlier Motorola tests. The GitHub Actions workflow builds and verifies the unsigned APK. Device testing and release signing are separate steps. [API guide](API.en.md)
