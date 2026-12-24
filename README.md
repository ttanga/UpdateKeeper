# UpdateKeeper

Offline Android utility for controlling system update components through [Shizuku](https://shizuku.rikka.app/). Supports Google/AOSP-based devices such as Pixel and Samsung devices. No root is required when Shizuku is started through Wireless debugging.

## Device-aware controls

UpdateKeeper detects the supported packages actually installed for Android user 0 and displays only those controls. The same APK can therefore retain the original Pixel/AOSP controls and add Samsung-specific controls.

| Component | Package / setting |
|---|---|
| Google Play Store | `com.android.vending` |
| AOSP / Factory OTA | `com.google.android.factoryota` |
| Samsung FOTA Agent | `com.wssyncmldm` |
| Samsung Software Update Agent | `com.sec.android.soagent` |
| Automatic OTA scheduling | `global ota_disable_automatic_update` |

A checkbox means **enabled**:
- Checked = the package/function is enabled.
- Unchecked = the package is disabled.
- For automatic OTA, checked means automatic scheduling is allowed (`0`); unchecked means it is blocked (`1`).
- If the OTA setting is absent (`null`), the app shows the system-default state rather than writing a value just by reading it.

Controls are independent. The bulk action **Disable all detected components** disables every supported package found on the device and sets the automatic OTA flag to `1`.

## Restore options

- **Restore state before disabling**: before the first bulk-disable operation, the app saves the package states and OTA setting locally. This action restores that snapshot. The snapshot is removed after a successful restore.
- **Reset to system defaults**: runs `pm default-state` for installed supported packages and deletes the OTA override. This restores OEM/system defaults, not a previous snapshot.

The snapshot is local app data. Uninstalling UpdateKeeper clears it. If the device has changed since the snapshot (for example, a package was removed), only still-installed packages are restored.

## Mainline information and limitations

The app retains diagnostic information about Google Play System Update (Mainline), including metadata version/date, ready staged sessions, boot reason, and approximate uptime.

**UpdateKeeper is not an absolute update blocker.** Mainline and OEM-specific update paths may operate independently of the controls shown here. A missing staged session does not prove that no update is downloaded or scheduled. The app does not delete downloaded OTA payloads or guarantee cancellation of an already staged installation.

All package commands explicitly target Android user 0. Other Android users / profiles are not modified.

## Install

1. Install and start **Shizuku**. On non-rooted devices, start it using Wireless debugging.
2. Open the repository's [Actions](https://github.com/ttanga/UpdateKeeper/actions/workflows/android-apk.yml) or [Releases](https://github.com/ttanga/UpdateKeeper/releases).
3. Download the APK artifact from a successful workflow run or the latest published release.
4. Install the APK and grant UpdateKeeper permission in Shizuku.
5. Tap **Обновить** to read the actual device state.

On non-root devices, Shizuku normally needs to be started again after reboot. The package states and OTA setting changed by UpdateKeeper are persistent across reboots.

## Build locally

Requires JDK 17, Android SDK Platform 36, and Gradle 8.13:

```bash
gradle :app:assembleDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds on pushes to `main`, pull requests, and manual dispatch. Release builds on `main` are signed using the repository's permanent signing secrets (`UPDATEKEEPER_KEYSTORE` and `UPDATEKEEPER_KEYSTORE_PASSWORD`). A new release asset is published for each successful main-branch build.

## Security

Shizuku UserService runs with the operating system's ADB shell identity. The Binder interface accepts only fixed operations and an explicit allowlist of four package names; it does not expose arbitrary shell execution. The app does not request the `INTERNET` permission and does not send telemetry.
