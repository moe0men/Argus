# Выпуск релизов Argus

Документ описывает структуру репозиториев, как выпустить новую версию и как обновление доходит до пользователя.

## Структура репозиториев

- **`moe0men/Argus`** — основной публичный репозиторий: исходный код и релизы. CI публикует APK в GitHub Releases этого репозитория.
- **`moe0men/Argus-releases`** — старый публичный репозиторий релизов. Он сохранён как действующий канал автообновления уже установленных версий: приложение читает манифест
  `https://raw.githubusercontent.com/moe0men/argus-releases/main/latest.json`,
  а при его недоступности — `https://api.github.com/repos/moe0men/argus-releases/releases/latest`.
  Эти адреса «зашиты» в уже установленные APK, поэтому репозиторий `Argus-releases` нельзя удалять, переименовывать или менять так, чтобы ссылки и формат `latest.json` перестали работать.

Проект переехал из схемы «закрытые исходники + публичное зеркало релизов» в обычный публичный репозиторий. `Argus-releases` остаётся каналом обновлений для старых версий. Текущий workflow публикует релизы только в `Argus`; чтобы уже установленные версии получали новые обновления, релиз нужно продолжать публиковать и в `Argus-releases` (это делается вне данного workflow).

## Как выпустить релиз

1. Поднимите версию в `app/build.gradle.kts` (`defaultConfig`):

   ```kotlin
   versionCode = 4          // обязательно увеличить на 1
   versionName = "1.2.1"    // человекочитаемая версия, без префикса v
   ```

   `versionCode` — то, что сравнивает Android при установке. Он должен строго увеличиваться от релиза к релизу, даже если `versionName` не меняется. CI берёт оба значения именно из этого файла.

2. Закоммитьте изменения и отправьте в `main`:

   ```bash
   git add app/build.gradle.kts
   git commit -m "release: 1.2.1"
   git push origin main
   ```

   Пуш в `main` собирает APK и складывает его в артефакты workflow, но не создаёт релиз.

3. Поставьте тег и отправьте его (тег должен начинаться с `v`):

   ```bash
   git tag v1.2.1
   git push origin v1.2.1
   ```

   Именно пуш тега `v*` запускает публикацию релиза. Имя тега и `versionName` должны совпадать (`v1.2.1` ↔ `1.2.1`).

4. Дождитесь зелёного workflow `build` в `moe0men/Argus` и проверьте релиз: <https://github.com/moe0men/Argus/releases>.

5. Для старых установленных версий опубликуйте тот же APK и обновите `latest.json` в `moe0men/Argus-releases` тем же способом, что использовался раньше. Формат манифеста:

   ```json
   {
     "version": "1.2.1",
     "versionCode": 4,
     "url": "https://github.com/moe0men/Argus-releases/releases/download/v1.2.1/Argus-1.2.1.apk",
     "sha256": "hex...",
     "sizeBytes": 1234567,
     "notes": "краткий список изменений",
     "publishedAt": "2026-12-03T17:15:06Z"
   }
   ```

   Поля: `version` — `versionName` без `v`; `versionCode` — то же значение, что в `app/build.gradle.kts`; `url` — прямая ссылка на APK в `Argus-releases`; `sha256` — контрольная сумма APK (hex, нижний регистр); `sizeBytes` — размер APK в байтах; `notes` — краткий список изменений; `publishedAt` — время публикации в UTC.

## Что делает CI

Workflow: `.github/workflows/build.yml`. Запускается на пуш в `main`, на тег `v*` и вручную (`workflow_dispatch`). Использует JDK 17 (Temurin) и Gradle wrapper проекта, имеет `permissions: contents: write`.

Шаги:

1. **Checkout** и **setup-java** (JDK 17).
2. **Decode keystore** — из секрета `KEYSTORE_BASE64` во временный `release.jks`.
3. **Build universal APK** — `./gradlew --no-daemon --stacktrace assembleRelease`, подпись берётся из секретов `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. APK переименовывается в `CallGuard-<versionName>.apk` и загружается артефактом workflow `CallGuard` даже для обычного пуша в `main`.
4. **Publish release** — только для тега `v*`: `softprops/action-gh-release@v2` создаёт/обновляет GitHub Release в текущем репозитории (`moe0men/Argus`) с тегом `vX.Y.Z`, именем `CallGuard vX.Y.Z` и APK.

Секреты, которые должны быть в `moe0men/Argus` (Settings → Secrets and variables → Actions):

| Секрет | Назначение |
| --- | --- |
| `KEYSTORE_BASE64` | keystore релизной подписи в base64 |
| `KEYSTORE_PASSWORD` | пароль keystore |
| `KEY_ALIAS` | alias ключа |
| `KEY_PASSWORD` | пароль ключа |

`MIRROR_TOKEN` текущему workflow больше не нужен. Не кладите токены и пароли в исходники, README или APK.

## Как приложение проверяет обновления

1. `UpdateChecker.latest()` сначала делает GET на `https://raw.githubusercontent.com/moe0men/argus-releases/main/latest.json` без авторизации.
2. Если манифест недоступен или битый — резервный запрос на `https://api.github.com/repos/moe0men/argus-releases/releases/latest`, откуда берётся ссылка на `.apk`.
3. Новее считается версия с большим `versionCode` (при отсутствии — по строке версии). Скачивание и установка — только после подтверждения пользователя, с проверкой `sha256`, если она есть в манифесте.

Поэтому для старых версий критично, чтобы `Argus-releases`, его `latest.json` и релизные APK оставались доступны и не переименовывались.

## Что менять нельзя

- Не удаляйте и не переименовывайте `moe0men/Argus-releases` ради совместимости со старыми версиями.
- Не меняйте URL манифеста и формат `latest.json`, на которые уже ссылаются установленные приложения.
- Не выпускайте релизы с другим ключом подписи: Android не установит обновление поверх старой версии.
- Не добавляйте секреты в репозиторий.
