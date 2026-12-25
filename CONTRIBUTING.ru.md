# Как помочь проекту

**English version: [CONTRIBUTING.md](CONTRIBUTING.md)**

Спасибо, что хочешь помочь! Сообщения об ошибках и изменения принимаются на русском и на английском.

## С чего начать

- **Что-то не работает:** открой issue. Больше всего помогают модель приставки, версия Android и версия приложения.
- **Не открывается фото или видео:** для форматов файлов есть отдельная форма.
- **Большое изменение:** сначала открой issue, чтобы двое не писали одно и то же.

Пожалуйста, не выкладывай личные фото, имена людей, пароли и адрес своего NAS.

## Как прислать изменение

1. Сделай форк репозитория и ветку от `main`.
2. Внеси изменение и прогони тесты (ниже).
3. Открой pull request. GitHub Actions прогонит все тесты, в том числе с настоящим сервером Samba, и соберёт APK:
   возьми в запуске артефакт `torrento-family` и попробуй его с пультом. Он ставится рядом с выпущенной версией и не
   трогает её вход в NAS.

Android SDK для этого не обязателен: включи Actions в своём форке и запусти **Build** вручную для своей ветки
(Actions → Build → Run workflow).

## Сборка и тесты

Нужны JDK 17, Android SDK (платформа 37.2) с NDK 29.0.14206865 и Rust.

```bash
rustup target add armv7-linux-androideabi aarch64-linux-android
cargo test --manifest-path rust/Cargo.toml    # ядро; не нужны ни Android, ни NAS
rust/build-android.sh                         # ядро для приставки
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Без NAS отладочная сборка может показать папку на самой приставке: папки в ней это разделы, папки в разделе это
поездки.

```bash
D=/sdcard/Android/data/io.github.nindzyago.torrentofamily.debug/files/demo
adb push demo-archive/. $D/
adb shell am start -n io.github.nindzyago.torrentofamily.debug/io.github.nindzyago.torrentofamily.MainActivity --es demo $D
```

## Где что лежит

| Папка | Что в ней |
|---|---|
| `rust/src/smb.rs`, `dirfs.rs`, `fs.rs` | доступ к файлам: SMB или папка на приставке |
| `rust/src/scan.rs`, `kinds.rs`, `names.rs` | как папки становятся фильмами и какие файлы считаются снимками |
| `rust/src/preview.rs`, `keyframe.rs` | миниатюры из фотографий и видео |
| `rust/src/library.rs`, `search.rs`, `cache.rs` | архив целиком, поиск, хранилище миниатюр |
| `app/src/main/java/…/data` | настройки, избранное, скрытые файлы, история |
| `app/src/main/java/…/media` | проигрывание и декодирование |
| `app/src/main/java/…/ui` | экраны |

## Правила

- **В архиве чьи-то воспоминания.** Изменить его может только `Fs::remove`: лишь те файлы, которые человек сам скрыл (и
  заметки программ и лёгкие копии при них), и лишь после вопроса. Других способов писать, переносить или удалять не добавляй.
- **Никаких наших серверов.** Приложение обращается только к хранилищу самого человека, а к GitHub лишь затем, чтобы узнать о новой
  версии и скачать её, и это можно выключить: без статистики и отчётов.
- **Всё работает с пульта.** Проверяй пультом, а не только мышью.
- **Приставка с 2 ГБ памяти должна справляться.** Обычно трудности с большими списками и картинками.
- **Каждый текст на двух языках**: `app/src/main/res/values` (английский) и `values-ru` (русский).
- Комментарии и сообщения коммитов на английском. К новому правилу и исправленной ошибке нужен тест.

## Как добавить язык

Скопируй файлы `app/src/main/res/values/strings*.xml` в `app/src/main/res/values-<язык>/` и переведи их вместе с
`plurals`. Потом добавь язык в `AppLanguage.Language` в файле `FamilyApp.kt`, например `German("de", "Deutsch")`.

## Выпуски

Push в `main` с новым `versionName` в `app/build.gradle.kts` собирает подписанный APK и публикует его
([release.yml](.github/workflows/release.yml)). Вместе с ним подними `versionCode` и опиши изменение в `CHANGELOG.md` и
`CHANGELOG.ru.md`.

Присылая изменение, ты соглашаешься, что оно выходит под [лицензией MIT](LICENSE).
