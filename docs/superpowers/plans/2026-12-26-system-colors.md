# Android's Material You colors follow the theme and wallpaper

## Goal

Picking another Omarchy theme or wallpaper in OmaLauncher++ recolors Android itself (quick
settings, notifications, Settings, keyboard, apps with dynamic color) within about two
seconds, without locking the phone or opening Android's Wallpaper & style.

## What exists

`OmarchyWallpaperService` reports the theme's palette to Android, accent first
(`themeWallpaperColors`), and calls `notifyColorsChanged()` when the palette changes. Android 12+
builds its colors from that. Upstream has the same code and nothing more (checked at 2f02a4c2).

Gaps:

1. **Only as Android's live wallpaper.** Otherwise Android never hears about the theme.
2. **It can be late.** SystemUI's `ThemeOverlayController` takes one color change after a
   wallpaper is set, then holds later ones until the screen turns off (Android 14 source).
   Android 16 and 17 have a flag, `theme_overlay_controller_wakefulness_deprecation`, that
   changes this check. Whether a given phone has it on has to be measured.
3. **Another wallpaper in the same theme changes nothing.** The colors come from the theme only.
4. **Grey themes turn blue.** Monet drops seeds with a chroma under 5 and falls back to Google
   blue. That hits `vantablack` and `white`; `solitude` is borderline.
5. **A preset color wins.** With a basic color picked in Wallpaper & style
   (`color_source = "preset"`), Android keeps it and ignores the wallpaper's colors.

## Approach

Two routes, one source of colors:

- **Reported (every install, no permission).** The live wallpaper keeps reporting colors, now
  also from the picture if the user wants that. Fixes 3. Gaps 1, 2, 4 and 5 are Android's limits here.
- **Direct (foss build, opt-in).** With `WRITE_SECURE_SETTINGS` the launcher writes the seed color
  to `Settings.Secure` `theme_customization_overlay_packages`, the setting Wallpaper & style
  uses. SystemUI observes it and recolors at once. Fixes 1, 2, 4 and 5. The permission is
  granted once from a computer and survives updates:
  `adb shell pm grant dev.omalauncher.pp android.permission.WRITE_SECURE_SETTINGS`

Rejected: setting a static image with `WallpaperManager.setBitmap` (loses animated wallpapers and
parallax, and Android picks the color from the image, not the theme); `CHANGE_OVERLAY_PACKAGES`
(system apps only).

### Setting

`system-colors` in style.toml, in `ForkStyle`:

| Value | Meaning |
|---|---|
| `"theme"` (default) | the theme's accent; what installs report today |
| `"wallpaper"` | the main color of home's wallpaper; an animated one's still picture |
| `"off"` | the direct route writes nothing and puts back what it replaced; the live wallpaper still reports the theme |

### What the direct route writes

It changes only these keys and keeps the rest of the JSON (fonts, icon shapes):

- `android.theme.customization.system_palette` and `.accent_color`: the seed as `RRGGBB`
- `android.theme.customization.color_source`: `home_wallpaper`, not `preset`, so picking an
  unrelated wallpaper later lets Android drop our color by itself
- `android.theme.customization.theme_style`: `MONOCHROMATIC` for a grey seed (Android 14+),
  otherwise the user's own style
- `_applied_timestamp`

The replaced values are saved before the first write, for `"off"`.

## Steps

### 0. Measure on the phone (before any code)

On the Pixel 6a (Android 17), with OmaLauncher++ as live wallpaper:

- `adb logcat -s ThemeOverlayController` while switching themes twice: is the second one
  "deferred until screen off"?
- `adb shell settings get secure theme_customization_overlay_packages`: is `color_source` `preset`?
- Save that value, write one with another `system_palette` using `adb shell settings put`, check
  that the system recolors at once, then put the saved value back.

If the second theme switch already recolors at once, the direct route only matters for gaps 1, 4
and 5; decide then whether to build steps 3 and 4.

### 1. Choose the colors (pure, tested)

New `theme/SystemColors.kt`: the seed for a source, theme colors and picture color; whether a seed
is grey; merging our keys into the existing JSON; restoring the saved ones. New
`SystemColorsTest`: grey accents, missing or broken JSON, unrelated keys kept, the user's
`theme_style` back after a grey theme, restore after `"off"`.

### 2. The setting and the reported route

- `ForkStyle.SYSTEM_COLORS`, its place in `StyleFile.ALL`, a case in `StyleTest`.
- `OmarchyWallpaperService`: compare and report the chosen `WallpaperColors` instead of the theme map.
  For `"wallpaper"`, use `WallpaperColors.fromBitmap` on home's image, or on
  `WidgetEngine.wallpaperStill` for an animated one. This is an upstream file: only the call goes in it.

This step can ship on its own.

### 3. The direct route

- `WRITE_SECURE_SETTINGS` in `app/src/foss/AndroidManifest.xml` only; the code checks
  `context.declares(...)` and that it's granted.
- New `system/SystemColorsWriter.kt`, started with one line in `Runtime`. It follows the theme,
  background, `wallpaper` and `system-colors`, waits until they've been still for about a second,
  writes off the main thread, and skips a write that changes nothing. This also covers edits of
  style.toml from Linux.
- Android 12+ only. A refused write is logged and leaves the reported route working.
- The saved values get a preference of their own, left out of backups in `BackupContents`
  (they belong to one phone).

### 4. Settings and docs

- Settings › style, under wallpaper: a "system colors" row with theme / wallpaper / off. Below it,
  when the permission is missing in the foss build, a note with the adb command and `[copy]`.
- Text in a new `strings_system_colors.xml` through `scripts/add-string.py`, in every language.
- A README bullet, and a line in the guest's AGENTS.md (`AgentGuide.kt`).

### 5. Check

- Every check in AGENTS.md "Build and test", play build included (its permissions must not change).
- On the phone: theme switch, wallpaper switch, animated wallpaper, `vantablack`, `"off"`
  restoring the old colors, a reboot, and the permission revoked.
- **Recoloring while the launcher is open.** Android may restart activities when system colors
  change. An open terminal, Linux window and home page must survive it.

## Not included

- **Android's dark mode.** A light theme such as `catppuccin-latte` gets the right hue but
  doesn't switch Android to light. That needs `MODIFY_DAY_NIGHT_MODE`, which adb can't grant to an app.
- **Exact theme colors.** Material You makes its own tones from one seed, so Android matches the
  theme's hue, not each hex value.
- **Samsung and other changed SystemUIs** on the direct route: untested. They keep the reported route.
