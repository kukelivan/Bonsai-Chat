# Сборка, подпись и установка APK

[English](BUILD.en.md) · [Bonsai Chat](../README.md)

Сборка не использует Gradle и не зависит от соседних папок. Для Linux x86_64 нужны JDK 17, инструменты Android, Bash, GNU coreutils, curl, tar, patch, zip и unzip. Добавьте `sdkmanager` из Android command-line tools в PATH. Рекомендуется установить их через [Android SDK Manager](https://developer.android.com/tools/sdkmanager) или [Android Studio](https://developer.android.com/studio/projects/install-ndk).

```bash
export ANDROID_SDK_ROOT=/absolute/path/to/android-sdk
export JAVA_HOME=/absolute/path/to/jdk-17
sdkmanager --licenses
sdkmanager --install 'platforms;android-34' 'build-tools;34.0.0' 'ndk;30.0.16248370' 'cmake;3.22.1'
./build-apk.sh
./scripts/verify-apk.sh dist/Bonsai-Chat-1.11-unsigned.apk
```

Можно не задавать `JAVA_HOME`, если `javac` нужной версии в PATH. Если NDK расположен отдельно, задайте `ANDROID_NDK_ROOT` на версию 30.0.16248370. Команды выполняйте из корня проекта.

## Профили движка

- **Публичный** — без аргументов. Используются десять библиотек официального Android Snapdragon runtime b12774 и своя сборка `libllama.so` с патчем графа. Сценарий сверяет SHA-256 исходного архива и всех упакованных ELF. Для сборки без сети задайте `BONSAI_RUNTIME_ARCHIVE` и `BONSAI_LLAMA_SOURCE_ARCHIVE` с путями к архивам бинарного выпуска и исходного тега b12774. Для изменения числа параллельных задач задайте `CMAKE_BUILD_PARALLEL_LEVEL` (по умолчанию 4).
- **Локальный** — `./build-apk.sh --local-runtime`. Использует уже подготовленные экспериментальные библиотеки в `runtime/local/`. Они нужны для локального сравнения с прежними замерами, игнорируются Git и не скачиваются автоматически. В этом историческом профиле скрыта настройка скорости. Контрольные суммы публичного и локального вариантов различаются.

## Подпись

Ключ должен принадлежать издателю и лежать за пределами проекта. Без ключа получается выровненный APK, который нельзя установить. Создайте ключ один раз или укажите существующий.

```bash
keytool -genkeypair -v -keystore /private/path/bonsai-release.jks -alias bonsai -keyalg RSA -keysize 3072 -validity 10000
export BONSAI_KEYSTORE=/private/path/bonsai-release.jks
export BONSAI_KEY_ALIAS=bonsai
./scripts/sign-apk.sh dist/Bonsai-Chat-1.11-unsigned.apk
```

Пароли вводятся интерактивно. При необходимости автоматизации допустимы секретные переменные `BONSAI_KS_PASS` и `BONSAI_KEY_PASS`. Не передавайте пароли в командной строке и не коммитьте ключ. Подписанный файл и его SHA-256 появятся в `dist/`. [Инструкция Android по подписи](https://developer.android.com/tools/apksigner)

Перенесите подписанный `dist/Bonsai-Chat-1.11.apk` на телефон и откройте его. Если установлены Android Platform Tools и включена USB-отладка, доступна установка с компьютера.

```bash
adb install -r dist/Bonsai-Chat-1.11.apk
```

Android разрешает обновление пакета `dev.bonsai.chat.noroot` только с подходящей подписью. Ключ от прежней локальной сборки в проект не входит. Не удаляйте установленное приложение без учёта того, что удаление очищает его локальную историю.

## Проверка на телефоне перед релизом

1. Установите подписанную сборку на совместимый телефон, не затирая чужую установку с другим ключом.
2. Загрузите обычный Q2_0, проверьте краткий ответ на 24 576 и настоящий HTP0 в логах.
3. Проверьте проектор, потоковый API и фон после «Домой» на Android 15+.
4. Проверяйте 65 536 и более высокие пресеты отдельно. Не называйте пресет успешным до загрузки и запроса на целевом телефоне.

Проверены сборка из чистого публичного архива, локальный профиль и подпись временным тестовым ключом. На Motorola Edge 70 Max проверены обновление 1.9 до публичной 1.10 и текстовая генерация через API на xhigh с окном 24 576 и кешем F16. [Данные замера](benchmarks/motorola-1.10.json)
