# Torrento Family

An Android TV app (`app/`) with its core in Rust (`rust/`). CONTRIBUTING.md says what is where and which rules hold.

## One look for all Torrento apps

[Torrento Drive](https://github.com/nindzyago/torrento-drive) and Torrento Family look alike on purpose. There is no shared
library; the same file lives in both.

- **Shared**: `app/src/main/java/…/ui/Style.kt` (the themes to choose from, typefaces, title style, corners, glow, frame and growth
  of what has the focus, windows, radio marks and switches), the fonts in `app/src/main/res/font` with their licences in
  `app/src/main/assets/font-licenses`, and the texts `settings_look` and `look_*`. The file is the same in both apps but for the package name.
- **Themes** (`Look`, Settings → Appearance): Classic (the default: Roboto, round buttons), Techno (Tektur, soft corners, glow), Omarchy
  (JetBrains Mono, windows with thin frames). The typeface (`Face`) can be chosen apart from the theme. Their names are saved on the boxes: do not rename them.
- A screen asks `Style.windows` only for what a theme with windows lays out differently, and frames its parts with `Modifier.window`.
  Look at a changed screen in all three themes.
- **Each app's own**: colours (`Palette` in `ui/Theme.kt`: pink here, orange in Drive), the logo, text sizes (`Type`), the
  screens themselves.
- **When the look changes in one app, make the same change in the other** in the same piece of work, with a release of both,
  unless the request names one app only. Then say that the two now differ.
- New screens take titles from `Heading`, corners from `Radius`, marks from `RadioMark` and `SwitchMark` and buttons from `TvButton` or `Pill`, not numbers of their own.

To compare, with both repositories side by side (prints nothing when they match):

```bash
S=app/src/main/java/io/github/nindzyago
diff <(sed s/torrentodrive/X/ ../torrento-drive/$S/torrentodrive/ui/Style.kt) <(sed s/torrentofamily/X/ ../torrento-family/$S/torrentofamily/ui/Style.kt)
```
