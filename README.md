# JaMask

A lightweight Android app (Kotlin, XML Views, ViewBinding, no heavy dependencies) that displays a custom floating notification banner with per-app custom sounds and live X/Y position sliders.

## Features

- **Floating Banner Overlay (`BannerOverlayManager.kt`)**
  - Uses `WindowManager` with `TYPE_APPLICATION_OVERLAY` and `Gravity.TOP or Gravity.START`.
  - Adaptive translucent frosted glass banner (`bg_banner_glass_light.xml` / `bg_banner_glass_dark.xml`) with **Auto / Light / Dark** glass theme (dark text on frosted white, white text on frosted dark), circular avatar, overlapping mini app icon badge, bold title, `"now"` timestamp, and 2-line message.
  - Choreographer-synced pop-down bounce animation (`OvershootInterpolator`) + iOS-style stacked banner layering when multiple notifications arrive (up to 3 stacked cards).
  - Configurable auto-dismiss duration (`1.0s`–`10.0s`), swipe-up to dismiss, and Android 14/15-safe `PendingIntent` redirect (`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`).
  - Real-time preview positioning and resizing via `showPreviewBanner(x, y, scalePercent, themeMode)` and `updatePreview(x, y, scalePercent, themeMode)`.
- **Incoming Call Banners with Accept / Decline (`BannerNotificationListener.kt`, `BannerOverlayManager.kt`)**
  - Detects ringing incoming calls from Phone, WhatsApp, Telegram, Discord, Messenger, etc. via Android 12+ `Notification.CallStyle` extras **and** universal notification action matching (English & Malay keywords).
  - Shows iOS-style circular red **Decline** and green **Accept** buttons right on the frosted-glass banner (scaled with your Banner Size slider), invoking the call's real `PendingIntent` with Android 14/15 `MODE_BACKGROUND_ACTIVITY_START_ALLOWED`.
  - Automatically dismisses via `onNotificationRemoved()` when the call ends or is answered elsewhere (or transitions to ongoing).
  - Includes a **Test Call** button to preview the call banner layout and buttons immediately.
- **Notification Listener & Custom Sound (`BannerNotificationListener.kt`)**
  - Extends `NotificationListenerService` and ignores ongoing, foreground-service, and group-summary notifications.
  - Extracts sender profile avatars from `MessagingStyle` / `largeIcon` and pairs them with the source app's mini badge.
  - Enabled automatically for every installed and newly installed app by default (individual apps can be toggled off, or use **All Off**).
  - Plays custom audio immediately with `MediaPlayer` (`AudioAttributes.USAGE_NOTIFICATION`) and releases cleanly on completion/error.
- **Main Settings Screen (`MainActivity.kt` & `activity_main.xml`)**
  - Live `Granted` / `Missing` status buttons for Notification Access and Overlay Permission (refreshed in `onResume()`).
  - Horizontal (X), Vertical (Y), **Banner Size (60%–140%)**, and **Notification Duration (1.0s–10.0s)** `SeekBar` sliders, plus **Auto / Light / Dark** Banner Glass Theme toggle.
  - **Global Banner & Sound** card: picking a global sound applies it to every app automatically (plus **Apply to All** and **All Off** buttons).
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
