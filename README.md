# UpdateKeeper

Simple offline Android utility to switch three system update-related settings using [Shizuku](https://shizuku.rikka.app/). Designed for **Pixel 6a (bluejay), Android 16**, with a universal APK for other Android 11+ devices where the same packages and commands are available.

## Features

- Google Play Store (`com.android.vending`): enable / disable.
- Factory OTA (`com.google.android.factoryota`): enable / disable if present.
- Automatic OTA: set `ota_disable_automatic_update` to `0` or `1`.
- **Restrict all**: disables both packages and sets OTA to `1`.
- **Restore system defaults**: resets package overrides with `pm default-state`; deletes OTA override with `settings delete global`.
- Displays real device values after every operation; reports errors and partial failures.
- No original-state snapshot, backups, database, network access, or telemetry.

**Important:** This is NOT an absolute update blocker. In particular, Google Play System Update (Mainline) can operate independently. Re-enabling Play Store does not automatically install updates.

## Install

1. Install and start **Shizuku** on the phone. For non-root Android, start it using Wireless Debugging, and repeat after phone reboots.
2. Open the repository's [Actions](https://github.com/ttanga/UpdateKeeper/actions/workflows/android-apk.yml), select a successful **Build Android APK** run and download the `UpdateKeeper-debug-apk` artifact ZIP.
3. Extract `app-debug.apk`, move it to the Pixel, permit installing apps from the file manager, and install.
4. Launch UpdateKeeper, tap **Подключить**, grant its permission in Shizuku, then **Обновить** to inspect actual state.

The APK is a debug-signed installable build. GitHub-hosted runners may use a **different debug signing key on subsequent runs**. If Android reports a signature mismatch when installing a newer build, uninstall the old UpdateKeeper first. This does not change Android update settings, but removes app data (the app stores no state).

## Build locally

Requires JDK 17, Android SDK 36, and Gradle 8.13:

```bash
gradle :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions installs Gradle explicitly; no locally generated binary `gradle-wrapper.jar` is required.

## Restore semantics

The reset operation executes:

```bash
pm default-state --user 0 com.android.vending
pm default-state --user 0 com.google.android.factoryota
settings delete global ota_disable_automatic_update
```

It restores **Android system defaults**, not a snapshot of the state before you started using this app. For packages this may differ from forcing `pm enable`, depending on OEM defaults. If any command is unsupported by your ROM or rejected by Android permissions, the app will display the failure and re-read state.

## Security

Shizuku UserService runs with the operating system's ADB shell identity; UpdateKeeper's Binder API uses an **explicit allowlist** of seven operations and does not execute arbitrary user-provided commands. No `INTERNET` permission is requested. Only install an APK from a workflow run you trust.
