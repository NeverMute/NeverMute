# NeverMute Android preview

The first native Android implementation of NeverMute, with an adaptive interface for a phone and Samsung DeX. The wide layout places the preview on the left, the post list in the middle, and the channel tree on the right.

Version: **0.1.0-preview.1**. Minimum Android version: **9 (API 28)**. The ARM64 APK is the intended package for the owner's Galaxy S26; the universal development APK additionally contains x86-64 emulator support. Physical S26/DeX verification remains pending.

![Wide-window interface in an Android emulator](docs/screenshots/wide-emulator.png)

## Try it

[Download the ARM64 APK](https://github.com/NeverMute/NeverMute/releases/download/android-v0.1.0-preview.1/NeverMute-0.1.0-preview.1.apk), install it, and open the local walkthrough. It demonstrates a real, signed local package without claiming network publication.

Create an owned channel, prepare its posts, inspect the generated previews, and use **Export** to save a signed publication archive. **Backup / Restore** exports an encrypted channel backup. **Channel Settings** controls folders, retention, automatic content downloads, and storage budgets.

Network actions are explicit: **Publish / retry this package**, **Refresh**, **Add Channel**, **Load file list**, and individual or complete content downloads. **Downloads** displays transfer states and pause/resume controls. A post prepared locally is not labelled as published.

See [TESTING.md](TESTING.md) for the passed local and network checks, remaining device validation, and local resource limits. Native peer transfer is verified between two emulator sessions; physical DeX compatibility remains to be tested on the phone.

## Build from source

Use JDK 17 or 21, Android SDK platform 35, and build tools 35.0.0. Configure `JAVA_HOME` and the SDK location. From this directory:

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

For an ARM64-only APK:

```sh
./gradlew :app:assembleDebug -PpreviewAbi=arm64-v8a
```

On Windows, use `gradlew.bat`, or the helper:

```powershell
.\build.ps1 -JdkHome <JDK-directory> -AndroidSdk <Android-SDK-directory>
```

The resulting APK is under `app/build/outputs/apk/debug/`. Development builds use the Android debug signing key. Keep the same signing key when producing updates that must preserve installed app data; signing keys and machine-specific paths are excluded from Git.

## Source layout

- `core/`: portable Java protocol implementation and integrity tests.
- `app/`: Android interface, private storage, cache policies, transfer service, and torrent/DHT integration.
- `app/src/androidTest/`: emulator UI and transport instrumentation.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): dependencies and licensing.

The [project README](../README.md) specifies the proposed network, discovery, package, and client behavior. This preview does not establish that every design requirement has completed device or network validation.
