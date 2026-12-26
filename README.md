# AdWatcher Overlay (Android / Kotlin)

A lightweight Android floating-overlay and Accessibility utility that monitors in-game ads and automatically dismisses them once the countdown ends and a real **Skip** or **Close (X)** control appears.

## Features
- **Full Floating Overlay Control** (`SYSTEM_ALERT_WINDOW`): Draggable pill that expands over your game into a compact control bar (Play/Pause, Close Ad Now, Smart vs. Aggressive mode, Auto-Back from Play Store, session counter, Hide/Stop).
- **Countdown-Aware Ad Detection** (`AccessibilityService`): Recognizes common mobile ad SDKs (AdMob, Unity Ads, AppLovin, IronSource, Vungle, Mintegral, Pangle, Meta Audience Network), waits out active countdown timers, filters out fake "Install / Play Now / AdChoices / Mute" buttons, and taps the real close target via `ACTION_CLICK` or gesture fallback.
- **Play Store Bounce-Back**: Automatically presses Back if an ad redirects to Google Play within 6.5 seconds of an ad screen.
- **Target Game Allowlist**: Restrict auto-closing to specific installed games or watch all apps.

## Build & Install (Android Studio)
1. Extract this ZIP and open the `AdWatcherOverlay` folder in **Android Studio** (Jellyfish / Koala / Ladybug or newer with JDK 17).
2. Let Gradle sync (downloads AndroidX & Material dependencies).
3. Run unit tests: `./gradlew test`
4. Connect your Android phone (Android 8.0 / API 26+) with USB Debugging enabled and click **Run** (or run `./gradlew assembleDebug` to generate `app/build/outputs/apk/debug/app-debug.apk`).

## First-Time Setup on Phone
1. Open **AdWatcher Overlay** and grant **Display Over Other Apps**.
2. Grant **Accessibility Watcher Service** (on Android 13+ sideloaded APKs, if Accessibility is grayed out as a "Restricted setting", open *App Info -> 3-dot menu -> Allow restricted settings* first).
3. Optionally select specific games under **Choose Target Games**.
4. Tap **Start Floating Overlay**, then launch your mobile game.

## Note on Game Policies
Some online or competitive mobile games restrict third-party accessibility automation or auto-clickers in their Terms of Service. Use with single-player/offline games or at your own discretion.

## Build in the Cloud (GitHub Actions — No Android Studio Needed)
1. Create a free (private or public) repository on GitHub.
2. Upload all extracted files from `AdWatcherOverlay/` to the repository root (make sure the `.github/workflows/build-apk.yml` folder is included).
3. Open the **Actions** tab in your repository — the **Build Debug APK** workflow starts automatically (or click **Run workflow**).
4. Once it turns green (~2 minutes), open the finished run and download **AdWatcherOverlay-debug-apk** under **Artifacts**, unzip it, and install `app-debug.apk` on your Android phone.
