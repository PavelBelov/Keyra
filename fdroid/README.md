# Первая публикация Keyra в F-Droid

Кандидат — **Keyra 0.1.3** (`xnet13.keyra`, код версии `4`). Для карточки подготовлены описания, иконки, восемь скриншотов и changelog `4.txt` в каждой из локалей `en-US` и `ru-RU`. Они хранятся в [Fastlane](../fastlane/metadata/android). Аудит зависимостей и графики описан в [LICENSE_AUDIT.md](LICENSE_AUDIT.md).

## До выпуска

1. Из корня Keyra запустить проверки. Нужны JDK 21, Android SDK Platform 36 и Build Tools 35.0.0. На Windows использовать `.\gradlew.bat` вместо `sh ./gradlew`.

   ```sh
   sh ./gradlew exportDependencyLicenses
   sh ./gradlew validateFdroid checkRelease :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
   ```

2. Проверить изменения в аудите и релизных файлах. [Исходный рецепт](metadata/xnet13.keyra.yml) содержит одну сборку. В Keyra поле `commit: v0.1.3` связывает рецепт со сценарием выпуска. В отдельном клоне `fdroiddata` поле `commit` должно содержать полный SHA коммита Keyra, из которого будет собран релиз. При изменении кандидата обновить SHA в копии для подачи.

3. При выборе даты подачи учитывать [условия включения](https://f-droid.org/docs/Inclusion_Policy/). Первый коммит датирован 9 ноября 2026 года. При продолжающейся активной разработке три месяца истекут 9 февраля 2027 года. Для более ранней заявки указать применимое исключение и подтверждение, например публичные отзывы пользователей.

## Автообновления

F-Droid проверяет стабильные теги вида `vMAJOR.MINOR.PATCH`. Для каждого тега `UpdateCheckData` читает `application.version.code` и `application.version.name` из корневого `app-info.properties`. `AutoUpdateMode: Version` позволяет создавать рецепт следующей версии по предыдущей сборке. Для следующего релиза увеличить код версии и сохранить соответствие имени версии тегу. `validateFdroid` проверяет извлечение обоих значений из текущих исходников.

До публикации тега проверка публичного репозитория видит последнюю выпущенную версию. Для кандидата с кодом 4 сообщение о том, что локальная версия новее, ожидаемо. После публикации команда `fdroid checkupdates xnet13.keyra` должна увидеть `0.1.3` (4).

## После публикации тега и APK

1. Убедиться, что опубликованный `v0.1.3` указывает на коммит из рецепта в `fdroiddata`. В клоне Keyra полный SHA можно получить командой `git rev-parse 'v0.1.3^{commit}'`. Если версия актуальна, в `Builds` оставить только её. Для более нового первого релиза обновить также `CurrentVersion` и `CurrentVersionCode`.
2. Проверить в GitHub Release файлы `keyra-0.1.3.apk`, `release.json` и `SHA256SUMS`. В рецепте `Binaries` указывает на подписанный APK, а `AllowedAPKSigningKeys` содержит SHA-256 сертификата постоянного ключа. Release workflow использует `apksigner --alignment-preserved true`.
3. Из корня клона `fdroiddata` выполнить команды ниже. Для последней команды нужна настроенная buildserver VM. В [инструкции для Docker](verification/README.md) также описаны независимая сборка и проверка переноса подписи. Использовать итоговый рецепт из клона `fdroiddata`.

   ```sh
   fdroid rewritemeta xnet13.keyra
   fdroid lint xnet13.keyra
   fdroid checkupdates xnet13.keyra
   fdroid scanner --refresh --exit-code xnet13.keyra:4
   fdroid build --server --test --verbose --scan-binary xnet13.keyra:4
   ```

4. Проверить, что F-Droid успешно сравнил подписанный эталон с APK из исходников. Сохранить результат для ревью. Проверки прежних версий, включая [исторический отчёт](verification/RESULTS-2026-11-12.md), относятся к указанным в них коммитам.
5. Подать из публичного форка MR `New app: Keyra` с одним файлом `metadata/xnet13.keyra.yml`. В описании показать работу с локальной KeePass-базой, WebDAV и конфликтами синхронизации, приложить скриншоты и результаты проверок. Свериться с [шаблоном MR](https://gitlab.com/fdroid/fdroiddata/-/tree/master/.gitlab/merge_request_templates) и [руководством по подаче](https://f-droid.org/docs/Submitting_to_F-Droid_Quick_Start_Guide/).
