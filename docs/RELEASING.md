# Выпуск релизов Argus

Документ описывает, как выпустить новую версию и как обновление доходит до пользователя.

## Как выпустить релиз

1. Поднимите версию в `app/build.gradle.kts` (`defaultConfig`):

   ```kotlin
   versionCode = 5          // обязательно увеличить на 1
   versionName = "1.2.2"    // человекочитаемая версия, без префикса v
   ```

   `versionCode` — то, что сравнивает Android при установке. Он должен строго увеличиваться от релиза к релизу, даже если `versionName` не меняется. CI берёт оба значения именно из этого файла.

2. Закоммитьте изменения и отправьте в `main`:

   ```bash
   git add app/build.gradle.kts
   git commit -m "release: 1.2.2"
   git push origin main
   ```

   Пуш в `main` собирает APK и складывает его в артефакты workflow, но не создаёт релиз.

3. Поставьте тег и отправьте его (тег должен начинаться с `v`):

   ```bash
   git tag v1.2.2
   git push origin v1.2.2
   ```

   Именно пуш тега `v*` запускает публикацию релиза. Имя тега и `versionName` должны совпадать (`v1.2.2` ↔ `1.2.2`).

4. Дождитесь зелёного workflow `build` и проверьте релиз: <https://github.com/moe0men/Argus/releases>.

Новый APK должен иметь тот же ключ подписи, что и предыдущие релизы, иначе Android не установит обновление поверх старой версии.

## Что делает CI

Workflow: `.github/workflows/build.yml`. Запускается на пуш в `main`, на тег `v*` и вручную (`workflow_dispatch`). Использует JDK 17 (Temurin) и Gradle wrapper проекта, имеет `permissions: contents: write`.

Шаги:

1. **Checkout** и **setup-java** (JDK 17).
2. **Decode keystore** — из секрета `KEYSTORE_BASE64` во временный `release.jks`.
3. **Build universal APK** — `./gradlew --no-daemon --stacktrace assembleRelease`, подпись берётся из секретов `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. APK переименовывается в `CallGuard-<versionName>.apk` и загружается артефактом workflow `CallGuard` даже для обычного пуша в `main`.
4. **Publish release** — только для тега `v*`: `softprops/action-gh-release@v2` создаёт/обновляет GitHub Release в репозитории `moe0men/Argus` с тегом `vX.Y.Z`, именем `CallGuard vX.Y.Z` и APK.

Секреты, которые должны быть в `moe0men/Argus` (Settings → Secrets and variables → Actions):

| Секрет | Назначение |
| --- | --- |
| `KEYSTORE_BASE64` | keystore релизной подписи в base64 |
| `KEYSTORE_PASSWORD` | пароль keystore |
| `KEY_ALIAS` | alias ключа |
| `KEY_PASSWORD` | пароль ключа |

Не кладите токены и пароли в исходники, README или APK.

## Как приложение проверяет обновления

Приложение читает JSON-манифест с информацией о последней версии, а при его недоступности использует GitHub API. Новее считается версия с большим `versionCode` (при отсутствии — по строке версии). Скачивание и установка — только после подтверждения пользователя, с проверкой `sha256`, если она есть в манифесте.

При выпуске релиза убедитесь, что манифест указывает на новый APK, а `version`, `versionCode`, `sha256` и `sizeBytes` соответствуют опубликованному файлу.
