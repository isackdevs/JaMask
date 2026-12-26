# JaMask

A lightweight Android app (Kotlin, XML Views, ViewBinding, no heavy dependencies) that displays a custom floating notification banner with per-app custom sounds and live X/Y position sliders.

## Features

- **Floating Banner Overlay (`BannerOverlayManager.kt`)**
  - Uses `WindowManager` with `TYPE_APPLICATION_OVERLAY` and `Gravity.TOP or Gravity.START`.
  - Clean rounded-pill banner (`banner_overlay.xml`) with app icon, bold title, and single-line message.
  - Slide-in / fade-out animations, auto-dismiss after 3.5 seconds, tap to open source app, swipe-up to dismiss.
  - Real-time preview dragging via `showPreviewBanner(x, y)` and `updatePreviewPosition(x, y)` using `updateViewLayout()`.
- **Notification Listener & Custom Sound (`BannerNotificationListener.kt`)**
  - Extends `NotificationListenerService` and ignores ongoing, foreground-service, and group-summary notifications.
  - Reads saved coordinates, per-app enabled states, and custom audio URIs from `SharedPreferences`.
  - Plays custom audio immediately with `MediaPlayer` (`AudioAttributes.USAGE_NOTIFICATION`) and releases cleanly on completion/error.
- **Main Settings Screen (`MainActivity.kt` & `activity_main.xml`)**
  - Live `Granted` / `Missing` status buttons for Notification Access and Overlay Permission (refreshed in `onResume()`).
  - Horizontal (X) and Vertical (Y) `SeekBar` sliders bounded to `resources.displayMetrics` with live preview movement, saving on release and hiding after 1.5 seconds.
  - Searchable `RecyclerView` of installed user apps with enable/disable switches and a **Sound** picker (`ActivityResultContracts.OpenDocument` + `takePersistableUriPermission`) displaying the chosen filename (with a clear button).

## Tech Stack

- **Kotlin** `2.0.21`
- **Android Gradle Plugin** `8.7.3` (Gradle `8.9`, Kotlin DSL)
- **SDK**: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`
- **UI**: XML Views, ViewBinding, Material 3 (`DayNight`)

## Building Locally

Open this folder in Android Studio or run with Gradle 8.9+ and JDK 17:

```bash
gradle assembleDebug
gradle assembleRelease
```

To sign `assembleRelease` with your own keystore, export:

```bash
export RELEASE_STORE_FILE=/path/to/your.keystore
export RELEASE_STORE_PASSWORD=your_store_password
export RELEASE_KEY_ALIAS=your_alias
export RELEASE_KEY_PASSWORD=your_key_password
```

If those environment variables are not set, `assembleRelease` falls back to debug signing so the output APK remains installable.
