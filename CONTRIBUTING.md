# Contributing

**Русская версия: [CONTRIBUTING.ru.md](CONTRIBUTING.ru.md)**

Thanks for helping! Issues and pull requests are welcome in English and in Russian.

## Where to start

- **Something does not work:** open an issue. The model of the box, its Android version and the version of the app
  help most.
- **A photo or a video does not open:** there is a separate issue form for file formats.
- **A bigger change:** open an issue first, so that nobody writes something twice.

Please never post private photos, names of people, passwords or the address of your NAS.

## Sending a change

1. Fork the repository and make a branch from `main`.
2. Make the change and run the tests (below).
3. Open a pull request. GitHub Actions runs all tests, also against a real Samba server, and builds an APK: take the
   artifact `torrento-family` from the run and try it with the remote. It is installed beside the released app and
   does not touch its login.

You do not need the Android SDK for this: turn on Actions in your fork and start **Build** by hand for your branch
(Actions → Build → Run workflow).

## Building and testing

What you need: JDK 17, the Android SDK (platform 37.2) with NDK 29.0.14206865, and Rust.

```bash
rustup target add armv7-linux-androideabi aarch64-linux-android
cargo test --manifest-path rust/Cargo.toml    # the core; needs neither Android nor a NAS
rust/build-android.sh                         # the core for the box
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Without a NAS a debug build can show a folder of the box itself: the folders in it are sections, the folders in a
section are trips.

```bash
D=/sdcard/Android/data/io.github.nindzyago.torrentofamily.debug/files/demo
adb push demo-archive/. $D/
adb shell am start -n io.github.nindzyago.torrentofamily.debug/io.github.nindzyago.torrentofamily.MainActivity --es demo $D
```

## What is where

| Folder | What is in it |
|---|---|
| `rust/src/smb.rs`, `dirfs.rs`, `fs.rs` | how files are reached: SMB, or a local folder |
| `rust/src/scan.rs`, `kinds.rs`, `names.rs` | how folders become films, and which files are pictures |
| `rust/src/preview.rs`, `keyframe.rs` | small pictures out of photos and videos |
| `rust/src/library.rs`, `search.rs`, `cache.rs` | the archive as a whole, search, the store of small pictures |
| `app/src/main/java/…/data` | settings, favourites, hidden files, history |
| `app/src/main/java/…/media` | playing and decoding |
| `app/src/main/java/…/ui` | the screens |
| `ideas/` | the server that takes ideas said in the app |

## Rules of the house

- **The archive is somebody's memories.** The only thing that may change it is `Fs::remove`, only for files the user
  has hidden before, or has asked to delete in the viewer, which hides them first (and notes of editors and light copies that belonged to them), and only after a question. Do not add another way to write, move or delete.
- **Nothing is sent unasked.** The app talks to the user's own storage, and to GitHub only to look for a new version and to download it, which
  can be turned off: no statistics, no crash reports. The one server of ours takes an idea when the user presses Send, see
  [PRIVACY.md](PRIVACY.md).
- **Everything works with a D-pad.** Try it with the remote, not only with a mouse.
- **It has to run on a box with 2 GB of memory.** Big lists and pictures are the usual trouble.
- **Every text in two languages**: `app/src/main/res/values` (English) and `values-ru` (Russian).
- Comments and commit messages in English. A new rule or a fixed bug comes with a test.

## Adding a language

Copy the files `app/src/main/res/values/strings*.xml` to `app/src/main/res/values-<language>/` and translate them,
including the `plurals`. Then add the language to `AppLanguage.Language` in `FamilyApp.kt`, for example
`German("de", "Deutsch")`.

## Releases

A push to `main` with a new `versionName` in `app/build.gradle.kts` builds a signed APK and publishes it
([release.yml](.github/workflows/release.yml)). Raise `versionCode` with it and describe the change in
`CHANGELOG.md` and `CHANGELOG.ru.md`.

By sending a change you agree that it is published under the [MIT license](LICENSE).
