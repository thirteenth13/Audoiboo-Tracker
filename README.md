# Audoiboo Tracker

Android-застосунок для відстеження книжкових серій із різних джерел, завантаження аудіокниг, локальної офлайн-озвучки текстів (TTS) і прослуховування.

## Основні можливості

- вбудовані джерела та каталоги метаданих: `Audioboo`, `FantLab`, `Google Books`, `Flibusta`;
- модульна система декларативних `.abplugin`-плагінів джерел (`plugins/catalog.json`): `Baza-Knig`, `Knigavuhe`, `Poleknig`, `Lis10book`, `Izib` (із перевіркою SHA-256 та декларативним WebView `mediaCapture`);
- об'єднаний крос-провайдерний пошук серій і книг (union cross-provider discovery) та фонове відстеження оновлень;
- локальний офлайн TTS-конвеєр: імпорт `FB2` / `FB2.ZIP` із Flibusta або вручну з пристрою → фоновий синтез через `Sherpa-ONNX` (`VITS` / `Supertonic`) у `WorkManager` із телеметрією швидкості й ETA та інтеграцією в бібліотеку плеєра;
- швидкий парсинг через JSoup із WebView fallback для складних сторінок;
- статуси книг `NEW`, `UNREAD`, `READING`, `READ`;
- автоматичний пошук посилань на архіви та аудіотреки;
- надійна черга завантажень із pause/resume/cancel, HTTP Range і перевіркою цілісності;
- розпакування архівів і структура `Автор → Серія → Книга`;
- SAF/MediaStore сумісне локальне сховище;
- вбудований Media3 audiobook player;
- черга відтворення, resume, позиція по треках і smart rewind;
- швидкість окремо для книги та серії;
- sleep timer, voice boost, broken-track tracking;
- історія прослуховування, закладки й статистика;
- теги та smart-фільтри бібліотеки;
- Android Auto / `MediaLibraryService`;
- віджет «Продовжити слухати»;
- резервне копіювання та WebDAV-синхронізація;
- автоматична перевірка серій через WorkManager.

## Зберігання даних

Основне сховище складається з трьох баз даних Room з експортованими схемами (`app/schemas/`):

- **`audoiboo.db` (Room v7, `AudoibooDatabase`)** — бібліотека серій і книг, теги, черга та resume плеєра, позиції треків, історія, закладки, статистика прослуховування, швидкості книг/серій, broken tracks, resume по серіях і таблиця локальної бібліотеки плеєра (`player_library`).
- **`audoiboo-sources.db` (Room v3, `SourceMetadataDatabase`)** — встановлені плагіни джерел, прив'язки серій і книг до провайдерів, доступність джерел, рішення зіставлення серій/книг і кеш псевдонімів авторів (`author_alias_cache`).
- **`managed-downloads.db` (Room v1, `ManagedDownloadDatabase`)** — керована черга та історія завантажень.

Налаштування застосунку зберігаються в Jetpack DataStore. SharedPreferences використовуються лише для окремих службових або локальних параметрів.

**Безпека секретів:** паролі WebDAV і облікові дані проксі шифруються через `AndroidKeyStore` (`AES-256-GCM`). Файли `webdav_sync.xml` і `network_fallback.xml` виключені з Android Auto Backup та передавання між пристроями (`backup_rules.xml`, `data_extraction_rules.xml`), а секрети не експортуються в JSON-резервні копії.

## Backup

Поточний формат резервної копії: `format 13` (зі зворотною сумісністю для `format <= 12`).

Backup містить бібліотеку серій і книг, статуси та archive URL, Room-стан плеєра (включно з `player_library`), метадані джерел (`sourceMetadata`), теги, налаштування DataStore, дані завантажень і очищений `networkFallback` без облікових даних проксі. Перед імпортом виконується перевірка формату та структури секцій; для вже існуючих серій збережено сумісний tracker-шлях відновлення.

## Технології

- Kotlin
- Jetpack Compose + Material 3
- Room (3 бази даних, `exportSchema = true`) + Paging 3
- Jetpack DataStore
- Media3 / `MediaLibraryService`
- Sherpa-ONNX (`VITS` / `Supertonic`) для офлайн TTS
- WorkManager
- JSoup + Android WebView fallback
- SAF / MediaStore
- `AndroidKeyStore` (`AES-256-GCM`)
- `minSdk 23`, `compileSdk` / `targetSdk 37`
- Android Gradle Plugin `9.3.0` (`libs.versions.toml`)
- JDK 17
- GitHub Actions

## Збірка

CI запускається для push у `main` і pull request у `main`:

```bash
gradle :app:testDebugUnitTest
gradle :app:lintDebug
gradle :app:assembleRelease
```

Workflow виконує unit tests, перевіряє Android lint (`abortOnError = true` із `lint-baseline.xml`), для PR збирає debug APK, а для `main` збирає підписаний release APK (із перевіркою provenance, R8 minification та resource shrinking), завантажує artifact і публікує dev prerelease.

## Поточна dev-версія

`1.1.6-dev` (`versionCode 116`).
