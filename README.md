# Torrento Family

An Android TV app for looking at the family's photos and videos that live on a home NAS: every trip
is a film on the big screen, the rest is one press away. A sibling of
[Torrento Drive](https://github.com/nindzyago/torrento-drive), made for the remote and for small
boxes with 2 GB of memory.

**Русская версия: [README.ru.md](README.ru.md)** · [Install on your TV](#install-on-your-tv) ·
[How to use it](#how-to-use-it) · [Download the APK](https://github.com/nindzyago/torrento-family/releases/latest/download/torrento-family.apk)

![A trip fills the screen](docs/screenshots/cinema.jpg)

- **Cinema.** One trip fills the screen: ↑↓ another trip, ←→ another picture of it, OK opens it.
- **Photos and videos apart**, in the way you like: two tiles and a switch in the album, two shelves on one
  screen, or one switch for the whole app (Settings, Photos and videos).
- **Folders** as they are on the NAS: a catalogue to walk through, and OK shows what is in a folder as
  films again. Grids stay quick with thousands of files.
  Final Cut libraries open as albums of their original clips.
- **Viewer** for photos (JPEG, HEIC, PNG, WebP, CR2 previews) and videos of phones, cameras, drones
  and camcorders, through the hardware decoders of the box.
- **Favourites**: hold OK on a photo, a video or a folder. They are parted by folders and open the folder of a picture.
- **Clean-up**: give hearts to the best of a folder and hide the rest. Hidden files can be brought back, or deleted
  in a separate step.
- **Several sources** together: more than one NAS, network folders, a folder on the box or on a USB stick.
- **Recent** folders, a **photo frame** (also as a screensaver) and **voice search** by the name of a trip.
- **Ideas by voice**: the light bulb at the top. Say what the app is missing, check the text and send it to the author
  ([what is sent](PRIVACY.md)).
- **Careful with the archive.** The app does not write, move or rename anything on the NAS. The one thing it can do is
  delete files that you have hidden yourself or the one on the screen, always after a question. Favourites, covers, turned photos and small pictures are kept on the box.

Not there yet: a PIN, a timeline and a map, DV, ProRes and DivX 3 videos.

Tried on a ZTE B866V2 box (Android 12) with a Synology NAS. Tests run the core against the file server of macOS and Samba.
Windows and other boxes have not been tried yet: if something is wrong, please open an
[issue](https://github.com/nindzyago/torrento-family/issues).

## Install on your TV

You need an Android TV / Google TV device with Android 9 or newer (32 or 64-bit ARM), and a NAS or a computer that
shares folders over SMB 2 or 3.

1. On the TV open Google Play (the Amazon Appstore on Fire TV) and install **Downloader** by AFTVnews.
2. In Downloader type the code **`7841531`** and press **Go**. It always leads to the newest version. The full address does
   the same:

   ```
   https://github.com/nindzyago/torrento-family/releases/latest/download/torrento-family.apk
   ```

3. If Android asks whether Downloader may install apps, allow it in the settings it offers, go back and press
   **Install**.
4. Open Torrento Family. It looks for NAS and computers in the home network by itself; choose yours, or enter its address.
5. Enter the name and the password, then choose the folder from a list. The password is stored encrypted on the box and
   goes nowhere but to the NAS or computer it belongs to.

With a computer at hand, `adb install torrento-family.apk` does the same.

### Updates

When a new version is out, the button **Update** appears at the top of the main screen. It shows what is new, and it is up
to you whether to take it: **Install**, **Not now** or **Skip this version**. The first time Android asks to let the app
install things. The login, favourites and settings stay.

To look yourself or to turn this off, go to **Settings → About**. Versions from 0.7.3 on can do it; update an older one
once with Downloader, over the installed one.

## How to use it

An ordinary remote is enough: arrows, OK and Back.

| Where | Button | What it does |
|---|---|---|
| Main screen | ↑ ↓ | another trip |
| | ← → | another picture of this trip |
| | OK | open the picture; on the tiles at the end of the row: all photos, all videos or the folders |
| | Back | to the top of the screen: **Home**, **Folders**, **Recent**, and on the right favourites, voice, photo frame, idea, settings |
| Looking at a photo | ← → | another picture |
| | OK | show one after another, OK again: pause |
| | ↑ | turn the photo by a quarter; it stays turned |
| Watching a video | ← → | 10 seconds back or forward |
| | OK | pause |
| Viewer | ↓ | a strip of pictures, ↓ again: add to favourites, turn the photo, make it the cover |
| | hold Back | delete this file from the NAS, after a question |
| A photo, a video or a folder | hold OK | into favourites or out of them |

Name your folders as you like. A year and a month in the name (`2024-05 Mountains`) are shown as the date of the trip.

### A user for the TV

It is a good idea to make a separate user on the NAS and let it see only the folders with photos and videos.
On a Synology: **Control Panel → User & Group → Create**, then choose the shared folders.

- **Read only** is enough for everything, including hiding files.
- **Read/Write** is needed only if you want to delete hidden files from the TV. Turn on the recycle bin of the shared
  folder first (**Control Panel → Shared Folder → Edit**), and have a second copy of the archive.

## More sources

**Settings → Sources** connects one more NAS, a folder on a computer, or a folder on the box or on a USB stick.

- After signing in, the folder is chosen from a list. You can also type it, with a folder inside: `Public/Photos`.
- Android asks once for access to the photos on the box and on sticks. Such files usually cannot be deleted from the
  app: Android does not allow it.
- When a stick is pulled out, its trips stay in the list, and the pictures come back together with it.
- Files from **Google Drive** can be shown as an ordinary folder. A Synology keeps a copy with the package Cloud Sync. On a
  computer Google Drive for desktop does it in the mirroring mode: share its folder.

### A folder on a Mac

1. **System Settings → General → Sharing**: turn on **File Sharing**.
2. Press ⓘ next to it and add the folder with your photos to **Shared Folders**.
3. Open **Options…** there and tick your account under **Windows File Sharing**. Without it the Mac does not accept the
   password from the TV.
4. On the TV choose this Mac, enter the name and password you sign in to it with, and choose the folder.

### A folder on a Windows computer

1. Right-click the folder: **Properties → Sharing → Share…**, choose yourself and press **Share**.
2. On the TV enter your Windows name and password. With a Microsoft account these are its email and password. A PIN does
   not work.

The computer has to be on and awake. If the folder is open to guests, enter the name `guest` and leave the password empty.

## Cleaning up a folder

1. Open a folder and hold **OK** on the pictures you like: they get a heart.
2. A button **Clean-up** appears at the top. It shows what stays and what goes; **OK** on a picture changes its side.
3. Press **Hide**. The rest is no longer seen anywhere in the app. The files are still on the NAS.
4. The button **Hidden** in the folder, or **Settings → Clean-up**, shows what is hidden. Hold **OK** to bring one
   picture back, or bring all back.
5. **Delete all** there removes the hidden files from the NAS for good, after a question. Files that Final Cut projects
   or DVD folders need are left alone.

In **Settings → Clean-up** you can choose between two looks (one grid with marks, or two halves) and between hiding and
deleting at once.

![Clean-up](docs/screenshots/cleanup.jpg)

## Small pictures

The app keeps small copies of pictures on the box, so that grids open quickly. 200 MB hold about 12 000 of them; when the
room is used up the oldest ones go and are read from the NAS again when needed. **Settings → Storage** changes the size.

## More screenshots

| | |
|---|---|
| ![A folder](docs/screenshots/grid.jpg) | ![Favourites](docs/screenshots/favorites.jpg) |
| ![Recent folders](docs/screenshots/recent.jpg) | ![Two halves](docs/screenshots/halves.jpg) |

## Build, change, translate

[CONTRIBUTING.md](CONTRIBUTING.md) tells how to build the app, what is where and how to send a change. What is new in
each version is in [CHANGELOG.md](CHANGELOG.md).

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
