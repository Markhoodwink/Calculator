# RuStore & GitHub Release Guide (MB-CAL)

Руководство для AI-агентов и разработчика по автоматической сборке и публикации новых версий `MB-CAL` (`io.github.markhoodwink.mbcal`) в **GitHub Releases** и **RuStore**.

---

## 1. Как устроена автоматизация

- **Flavors (`app/build.gradle.kts`)**:
  - `github` — `ENABLE_GITHUB_UPDATER = true` (проверяет обновления через GitHub Releases).
  - `rustore` — `ENABLE_GITHUB_UPDATER = false` (обязательно для модерации RuStore).
- **CI/CD (`.github/workflows/release.yml`)**:
  - На каждый push в `master`/`main` и PR прогоняет юнит-тесты и проверяет сборку `rustoreDebug`.
  - На push тега `v*` (например, `v2.2.3`):
    1. Прогоняет юнит-тесты (`./gradlew testRustoreDebugUnitTest`).
    2. Декодирует release keystore из секрета `KEYSTORE_BASE64`.
    3. Собирает два подписанных release-APK: `assembleGithubRelease` и `assembleRustoreRelease`.
    4. Извлекает русские release notes из `README.md` (секция `## ✨ Что нового в версии X.Y.Z` до ближайшего `---` или `##`).
    5. Создаёт **GitHub Release** с `MB-CAL-vX.Y.Z.apk`.
    6. Запускает `.github/scripts/rustore_upload.py` для публикации `MB-CAL-vX.Y.Z-rustore.apk` в RuStore.

---

## 2. Какие секреты должны быть в GitHub

Все 6 секретов настраиваются в **GitHub → Settings → Secrets and variables → Actions**:

| Секрет | Назначение | Откуда брать |
|---|---|---|
| `KEYSTORE_BASE64` | Релизный `.jks` в Base64 | Файл из `storeFile` в локальном `keystore.properties` (по умолчанию `C:\Users\markb\mbcal-keystore\mbcal-release.jks`). |
| `KEYSTORE_PASSWORD` | Пароль хранилища | `storePassword` из `keystore.properties` |
| `KEY_ALIAS` | Алиас ключа | `keyAlias` из `keystore.properties` |
| `KEY_PASSWORD` | Пароль ключа | `keyPassword` из `keystore.properties` |
| `RUSTORE_KEY_ID` | ID ключа API RuStore | RuStore Консоль → *API RuStore* |
| `RUSTORE_PRIVATE_KEY` | Приватный ключ API RuStore | Выдаётся один раз при создании ключа в RuStore Консоли |

> **Важно**: Если нужно перегенерировать `KEYSTORE_BASE64`, проверяйте путь `storeFile=` в локальном `keystore.properties` (в корне репозитория может лежать другой `.jks`, не используемый в `keystore.properties`). Команда PowerShell для копирования правильного keystore в буфер обмена:
> ```powershell
> [Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\Users\markb\mbcal-keystore\mbcal-release.jks")) | Set-Clipboard
> ```

---

## 3. Чеклист выпуска новой версии (для агента)

Когда пользователь просит выпустить новую версию:
1. В `app/build.gradle.kts` увеличить `versionCode` на `+1` и обновить `versionName` (например, `"2.2.3"`).
2. В `README.md` добавить сверху блок `## ✨ Что нового в версии 2.2.3` на русском языке и отделить его `---`.
3. Прогнать локально тесты:
   ```powershell
   .\gradlew testGithubDebugUnitTest testRustoreDebugUnitTest
   ```
4. Убедиться через `git status`, что `keystore.properties` и `*.jks` не попали в индекс.
5. Сделать коммит, поставить тег `vX.Y.Z` и отправить в `origin`:
   ```powershell
   git add -A
   git commit -m "Release vX.Y.Z: <краткое описание>"
   git tag vX.Y.Z
   git push origin master vX.Y.Z
   ```

---

## 4. Особенности и диагностика RuStore Public API

- **Почему черновик не виден в веб-консоли до `/commit`**: по правилам RuStore API загруженные через API файлы не отображаются в веб-интерфейсе до вызова `/commit` (отправки на модерацию).
- **Ошибка `HTTP 429: Превышен лимит одновременно модерируемых приложений`**:
  - На аккаунте разработчика уже есть версия/приложение на модерации.
  - Скрипт `.github/scripts/rustore_upload.py` не тратит время на повторы, сохраняет загруженный черновик с APK на сервере RuStore и выводит `::warning::`.
  - После завершения текущей модерации достаточно в GitHub Actions нажать **Re-run failed jobs** (или **Re-run all jobs**).
- **Ошибка `KeytoolException: keystore password was incorrect`**: `KEYSTORE_BASE64` на GitHub не соответствует файлу `storeFile` из `keystore.properties` (или скопирован с лишними символами).
- **Если нужно загружать только в черновик без `/commit`**: в `.github/workflows/release.yml` поменять `RUSTORE_PUBLISH: "true"` на `"false"`.
