# Публикация на GitHub

Рекомендуемое имя репозитория — `Bonsai-Chat`, для первого релиза подготовлена версия `1.10` и предложен тег `v1.10`.

1. Добавьте исходники, документацию и лицензии. Убедитесь с помощью `git status --ignored --short`, что `runtime/local/`, `runtime/upstream/`, `dist/`, модели и ключи не попадут в коммит. Не добавляйте их принудительно.
2. Проверьте `git diff --cached --check` и содержимое индекса, затем создайте коммит. Создайте пустой репозиторий GitHub на нужном аккаунте. Добавьте его реальный адрес как `origin` и отправьте ветку `main`. Не переносите локальную документацию по устройству или данные приложения.
3. Соберите публичный профиль, проверьте состав APK, подпишите ключом издателя и проверьте именно этот APK на телефоне по [инструкции](BUILD.md). Для публичного релиза не используйте `-local`, отладочную подпись или старый экспериментальный APK.
4. Во вкладке Releases создайте черновик `v1.10`. Возьмите описание из [RELEASE_NOTES.md](../RELEASE_NOTES.md), приложите подписанный `Bonsai-Chat-1.10.apk` и `Bonsai-Chat-1.10.apk.sha256`. После проверки опубликуйте релиз.

[Создание репозитория](https://docs.github.com/en/repositories/creating-and-managing-repositories/creating-a-new-repository) · [Публикация GitHub Release](https://docs.github.com/en/repositories/releasing-projects-on-github/managing-releases-in-a-repository) · [Права и лицензии](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/licensing-a-repository)
