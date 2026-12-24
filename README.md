# Torrento Family

An Android TV app for looking at the family's photos and videos that live on a home NAS: every trip
is a film on the big screen, the rest is one press away. A sibling of
[Torrento Drive](https://github.com/nindzyago/torrento-drive), made for the remote and for small
boxes with 2 GB of memory.

**Русская версия: [README.ru.md](README.ru.md)**

- **Cinema.** One trip fills the screen: ↑↓ another trip, ←→ another picture of it, OK opens it.
- **Photos and videos apart**, in the way you like: two tiles and a switch in the album, two shelves on one
  screen, or one switch for the whole app (Settings, Photos and videos).
- **Folders** as they are on the NAS: a catalogue to walk through, and OK shows what is in a folder as
  films again. Grids stay quick with thousands of files.
  Final Cut libraries open as albums of their original clips.
- **Viewer** for photos (JPEG, HEIC, PNG, WebP, CR2 previews) and videos of phones, cameras, drones
  and camcorders, through the hardware decoders of the box.
- **Favourites**: hold OK on a photo, a video or a folder. A **photo frame** (also as a screensaver) and **voice search** by the name of a trip.
- **Read-only.** The app never changes, moves or deletes anything on the NAS: the part that talks to
  it has no code for writing. Favourites, covers and small pictures are kept on the box.

Not there yet: hidden folders and a PIN, a timeline and a map, DV, ProRes and DivX 3 videos.

## Requirements

- An Android TV / Google TV device, Android 9 (API 28) or newer, 32 or 64-bit ARM.
- A NAS or a computer that shares folders over SMB 2 or 3. An account that may only read is enough,
  and a good idea.

At the first start the app looks for a NAS in the home network and asks for the name and the
password. The password is stored encrypted on the box and goes nowhere but to the NAS.

## Build

GitHub Actions builds a debug APK for every push ([build.yml](.github/workflows/build.yml)): open the
run and take the artifact `torrento-family-debug`. To build it yourself you need JDK 17, the Android
SDK (platform 37.2) with the NDK 29.0.14206865, and Rust with two more targets:

```bash
rustup target add armv7-linux-androideabi aarch64-linux-android
rust/build-android.sh          # the core, goes to app/src/main/jniLibs
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Without a NAS, a debug build can show a folder of the box itself
(folders in it are sections, folders in a section are trips):

```bash
D=/sdcard/Android/data/io.github.nindzyago.torrentofamily/files/demo
adb push demo-archive/. $D/
adb shell am start -n io.github.nindzyago.torrentofamily/.MainActivity --es demo $D
```

## How it is made

- `rust/`: the core, a library in Rust. SMB, the rules that turn folders into films, search, the
  previews stored inside photos, the cache. `famcli` is the same core as a command for the terminal;
  its build for 32-bit boxes is the artifact `famcli-armv7`
  (`adb push famcli /data/local/tmp && adb shell chmod +x /data/local/tmp/famcli`).
- `app/`: Kotlin, Compose for TV and Media3.
- `art/brand/`: the sign and the script that draws it.

## License

The code in this repository is under the [MIT license](LICENSE).

The app also contains the FFmpeg audio decoder for Media3 by the Jellyfin project
([jellyfin-androidx-media](https://github.com/jellyfin/jellyfin-androidx-media)), which is under the
**GPL-3.0**. It plays the AC-3 and DTS sound that many boxes cannot. An APK built from here is
therefore a combined work: whoever passes it on has to follow the GPL-3.0, including access to the
source code. Without that dependency (`app/build.gradle.kts`) the MIT license is all there is on our side.

The name in the logo is drawn with the outlines of Space Grotesk (OFL 1.1).
