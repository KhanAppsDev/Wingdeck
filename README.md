# WingDeck

A small, no-frills Android launcher and posture engine for the **LG Wing 5G (`winglm`)**, plus a PC companion script that checks the phone, deploys builds, and walks you through testing each state with a **y / n satisfaction prompt**.

- **No dependencies at all:** no AndroidX, no Compose. It uses only the built-in Android views. The release APK should be well under 100 KB.
- **Sensor only when swivelled:** when the phone is closed, the accelerometer listener is switched off.
- **Live tuning:** sizes, padding, columns and panels change over adb, with no recompile needed.

---

## Start here (Windows)

1. Plug the phone in with USB debugging on.
2. Double-click **START-HERE.bat**. A window with buttons opens. Every question shows up as **Yes / No / Continue** buttons, so there's nothing to type.
3. **Getting updates:** press **⬇ Get updates**. It applies the newest version from GitHub (if set up in `tools/update-source.json`), or else the newest `WingDeck*.zip` in your Downloads folder. No unzipping. Your logs, settings and results are kept. The window also checks for updates by itself and shows a banner.
4. **📱 Start coach on phone** is the main way to work. The phone shows a card that tells you how to hold it, notices when you have, and asks 👍 / 👎. 👎 opens tap-to-tweak chips (text size, columns, spacing, small-screen panel, re-record angle…) that change the layout instantly. Everything you tap shows up live in the PC window. The **Coach** and **Progress** buttons are also on WingDeck's home screen, so you can start the coach without the PC.
5. **Learning:** your tweaks become the new defaults, and the small-screen favourites follow the apps you open most. **Progress** (phone or PC) shows overall % done, what's next, and what WingDeck has learned.
6. **Copy report for Claude** puts your phone feedback, progress and recent logs on the clipboard. Paste it into the chat.
7. Prefer typing? Run `START-HERE.bat text` for the old menu.

The test answers one question: can WingDeck keep its own interactive screen on the 3.9" display while another app (YouTube) runs on the 6.8" one? The answer decides how Launcher v2 gets built:

| Result | Meaning |
|---|---|
| **A · PASS** | Independent deck works → full Launcher v2 |
| **B · PARTIAL** | Only a "display over other apps" panel works → Launcher v2 built on that |
| **C · LIMITED** | Small screen only while WingDeck is in front → deck stays a home-screen feature |
| **D · BLOCKED** | Nothing draws there → check LG's second-screen app list and retry |

---

## What the seven states actually are

The Wing has **two physical states**. Either it's closed, or the main screen is swivelled 90° clockwise into a T. The hinge only goes one way, so the two screens can never lie flat side by side. WingDeck builds six states from those two, using the angle you hold the phone at:

| State | Physical meaning | How it's detected | Main 6.8" screen | Small 3.9" screen (default panel) |
|---|---|---|---|---|
| `\|` CLOSED | Closed, held upright | No secondary display ON + gravity | Single-column text app list, big clock | Off (or `clock`) |
| `▭` WIDE | Closed, held sideways | No secondary display ON + gravity | Multi-column app grid | Off |
| `T` T | Swivelled, held upright | Secondary ON + gravity | Multi-column app grid | **deck**: media keys, volume, 6 favourites |
| `⊥` INVERTED | Swivelled, upside down | Secondary ON + gravity | App grid | **nav**: Back / Home / Recents / Notifs / volume |
| `⊢` LEFT | Swivelled, rotated 90° left | Secondary ON + gravity | Grid with clock strip on the left | **toggles**: torch, Wi-Fi, internet, volume, settings |
| `⊣` RIGHT | Swivelled, rotated 90° right | Secondary ON + gravity | Grid with clock strip on the right | **toggles** |
| `-` FLAT | Swivelled, lying face-up on a table | Secondary ON + gravity | App grid | **clock**: big clock, date, media keys |

The original brief described `-` as "both screens side by side in widescreen". The hardware can't do that, so WingDeck uses `-` for the phone lying flat on a table, which is the closest real position. If you'd rather use it for something else, change `panel_FLAT`.

A small grey marker (`T`, `⊥`, …) in the corner of the main screen shows which state the engine thinks it's in.

---

## Requirements (on your PC)

- **Android Studio** (easiest), or JDK 17 plus the Android SDK with `ANDROID_HOME` set. The first build downloads Gradle 8.9 and the Android Gradle plugin automatically.
- **adb** (Android platform-tools) on your PATH.
- **Python 3.8+**. The PC script uses only the standard library.
- On the phone: Settings › System › Developer options › **USB debugging** on.

If you open the folder in Android Studio, it creates `local.properties` for you. If you only use the command line, create that file with `sdk.dir=/path/to/Android/Sdk`.

---

## Walkthrough

All commands run from the project folder.

### Step 1: Check the connection
```
python tools/wingdeck.py check
```
This lists the device and Android version, `wm size`, and every display the system reports. Run it once closed and once swivelled. When swivelled you should see a second display (about 1080 × 1240).

### Step 2: Build, install, and set as home
```
python tools/wingdeck.py deploy
```
This builds the debug APK, installs it with `adb install -r`, runs `cmd package set-home-activity com.wingdeck/.HomeActivity`, and launches it.

### Step 2b: Calibrate (once)
```
python tools/wingdeck.py calibrate
```
You'll be asked to hold the phone in T, ⊥, ⊢, ⊣ and - in turn, pressing Enter for each. The app records which way gravity points at each angle. This matters because the accelerometer could be in either half of the Wing, so the built-in default directions are only a guess. The script warns you if two angles came out too similar.

### Step 3: Interactive test loop
```
python tools/wingdeck.py test              # you physically move the phone
python tools/wingdeck.py test --simulate   # the script forces each state over adb
python tools/wingdeck.py test --only T FLAT --shots   # just some states, with screenshots
```
For each state, the script tells you how to hold the phone and waits for the phone to detect it. It then shows the **settle time** (how long the angle had to stay steady) and the **redraw time** (from switching to the new layout being on screen). Then it asks:

```
[WingDeck Test Runner] State 'T' deployed. Are you satisfied with the layout and response speed? (y = continue to next state / n = adjust parameters)
```

If you answer **n**, a menu opens. You can change text size, padding, columns, deck button size, which panel the small screen shows, switch delay, strip side, favourites, or re-calibrate that angle. Changes apply instantly and the redraw time is reported again. If you edited Kotlin code, choose **r** to rebuild and reinstall without leaving the loop. Results are saved to `tools/test-results.json`.

### Step 4: Release build
```
python tools/wingdeck.py deploy --release
```
This builds with R8 minification and resource shrinking (`./gradlew assembleRelease`), then installs it and sets it as home. The release build is signed with your local debug key so it can be sideloaded. If you ever want to distribute it, swap in your own keystore in `app/build.gradle.kts`.

**Note:** if you installed a debug build from a different machine, `adb uninstall com.wingdeck` first. Uninstalling also clears your calibration.

---

## Other commands

```
python tools/wingdeck.py watch            # live feed of state changes with timings
python tools/wingdeck.py dump             # engine state, displays, gravity, all settings
python tools/wingdeck.py sim LEFT         # force a state (CLOSED T INVERTED LEFT RIGHT FLAT)
python tools/wingdeck.py sim AUTO         # back to real sensors
python tools/wingdeck.py set columns 4    # change any setting live
python tools/wingdeck.py set columns      # (no value) reset that setting to default
```

### All settings

| Key | Default | Meaning |
|---|---|---|
| `textSize` | 20 | App label size (sp) |
| `padding` | 16 | Outer padding on both screens (dp) |
| `columns` | 3 | App columns when swivelled |
| `deckButton` / `deckText` | 72 / 18 | Small-screen button height (dp) / text size (sp) |
| `debounceMs` | 250 | How long a new angle must hold before switching |
| `minConfidence` | 0.65 | How closely the angle must match a calibrated one (0–1) |
| `swivelSource` | auto | `auto` (secondary display ON), `display` (it exists), `rotation` (main screen is landscape) |
| `secondaryWhenClosed` | off | `off` or `clock` |
| `panel_T` … `panel_FLAT` | see table above | `deck`, `media`, `nav`, `toggles`, `clock`, `apps` |
| `strip_LEFT` / `strip_RIGHT` | start / end | Clock strip side: `start`, `end`, `none` |
| `favorites` | first 6 apps A–Z | Comma-separated package names, e.g. `com.spotify.music,org.videolan.vlc` |
| `accent` | #7FD1FF | Accent colour |

The adb hooks only accept broadcasts from senders holding `android.permission.DUMP`. That means adb shell can drive them but other apps on the phone can't.

---

## Optional: Back / Recents buttons

Android doesn't let an ordinary app press Back or open Recents. To make the **nav** panel's Back, Recents and Notifs buttons work, enable **Settings › Accessibility › WingDeck deck buttons**. The service does nothing except those three actions. It doesn't read screen content (`canRetrieveWindowContent=false`). Every other button works without it.

---

## Known limits and things to verify on your phone

1. **LG's whitelist for the second screen.** LG only lets approved apps appear on the 3.9" screen. If the runner reports `small screen: blocked:…`, open the phone's Swivel or second-screen settings and allow WingDeck there, then re-test. The main-screen launcher works either way.
2. **Swivel detection is inferred, not read from a hinge sensor.** WingDeck treats "second display is ON" as swivelled, because no public hinge-angle API exists on this phone. If `check` shows the secondary display staying ON while closed, run `set swivelSource rotation`.
3. **The deck shows while WingDeck is on screen.** When another app is open full-screen, Android hides the launcher's secondary panel and LG's Swivel Home takes over the small screen. Keeping the deck over other apps would need a "display over other apps" overlay service, which would be the next feature to add.
4. **This build hasn't been compiled yet.** It was written in an environment without the Android SDK. If Gradle reports an error on first build, paste it back and it can be fixed quickly.

---

## Reverting to stock

```
python tools/wingdeck.py revert
```
- **Option 1** opens *Default home app* on the phone so you can pick the LG launcher again. WingDeck stays installed.
- **Option 2** uninstalls WingDeck, and pressing Home goes straight back to the LG launcher.

Manual alternative: Settings › Apps › Default apps › Home app › *Home*.

---

## Code map

```
app/src/main/java/com/wingdeck/
  Posture.kt               six states + symbols
  PostureEngine.kt         display listener + accelerometer → posture (debounced, calibrated)
  HomeActivity.kt          launcher, per-posture layouts, adb hooks, timing logs
  SecondaryPresentation.kt 3.9" panels: deck, media, nav, toggles, clock, apps
  Config.kt                every tunable + calibration vectors
  AppRepository.kt         app list + favourites
  DeckAccessibilityService.kt  optional Back/Recents/Notifs
  Ui.kt                    tiny view helpers
tools/wingdeck.py          PC companion (check, deploy, calibrate, test, watch, revert)
```
