# Bonsai Chat 1.11

## Русский

Девять режимов ускорения теперь доступны в основном Bonsai Chat без root. Установите **Bonsai-Chat-1.11.apk** поверх 1.10. Идентификатор приложения и сертификат подписи сохранены. Существующие чаты и выбранный GGUF доступны после обновления.

Откройте **Окно → Настроить → Вычисления Bonsai при генерации**, выберите режим и перезагрузите модель. Можно пропускать отдельные FFN, уменьшать глубину или сочетать оба способа. Полный расчёт выбран по умолчанию. Настройка действует для текстового чата и API. Изображения используют полный граф.

В испытании на Motorola Edge 70 Max режим «12 блоков, пропуск 8 FFN» обработал 4096 токенов рассуждения за 194,64 с (21,04 токена/с с учётом всего запроса). До лимита финальный ответ не появился. При входе 19 946 токенов генерация шла со скоростью 15,83–15,88 токена/с. Приближённые режимы могут существенно ухудшать ответы.

## English

Bonsai Chat 1.11 adds nine optional compute modes to the main rootless Android app. Install **Bonsai-Chat-1.11.apk** over 1.10 to keep your chats and selected model. The package ID and signing certificate are the same.

Open **Окно → Настроить → Вычисления Bonsai при генерации**, select a mode, then unload and reload the model. Text chat and the API support skipping FFNs, reducing depth, or combining both. Full compute remains the default and is used for image sessions.

On a Motorola Edge 70 Max, the 12-block mode with eight skipped FFNs streamed 4096 reasoning tokens in 194.64 s (21.04 tokens/s end to end). Generation hit the limit before a final answer. With a 19,946-token prompt, decode throughput was 15.83–15.88 tokens/s. Approximate modes can substantially reduce answer quality.
