# NeverMute Android preview

The first native Android implementation of NeverMute, with an adaptive interface for a phone and Samsung DeX. The wide layout places the preview on the left, the post list in the middle, and the channel tree on the right.

Version: **0.1.0-preview.4**. Declared minimum Android version: **9 (API 28)**. The ARM64 APK is intended for the owner's Galaxy S26; the universal development APK additionally contains x86-64 emulator support.

The owner has confirmed use on a Samsung Galaxy S26 in DeX and created a real publication. A Windows receiver independently discovered and downloaded its complete signed package: **11 files, 52,752 bytes**, all verified. Physical phone-mode UI checks and the complete DeX resize/input/monitor-disconnection matrix remain pending.

![Wide-window interface in an Android emulator](docs/screenshots/wide-emulator.png)

## Try it

[Download the ARM64 APK](https://github.com/NeverMute/NeverMute/releases/download/android-v0.1.0-preview.4/NeverMute-0.1.0-preview.4.apk), install it, and open the local walkthrough. It demonstrates a real, signed local package without claiming network publication.

Create an owned channel, prepare its posts, inspect the generated previews, and use **Export** to save a signed publication archive. **Backup / Restore** exports an encrypted channel backup. **Channel Settings** controls folders, retention, automatic content downloads, and storage budgets.

Network actions are explicit: **Publish / retry this package**, **Refresh**, **Add Channel**, **Load file list**, and individual or complete content downloads. **Downloads** displays transfer states and pause/resume controls. A post prepared locally is not labelled as published.

In a wide window, use the **−** button at the top right of the post list or channel list to collapse that pane into a narrow rail. Use **+** on the rail to reopen it. Both lists can be collapsed independently, giving their space to the preview. Pane visibility and expanded widths are retained across window changes and reopening the app. Phone-sized windows keep the sequential channel, post, and preview screens.

[View the emulator with both lists collapsed](docs/screenshots/wide-collapsed-emulator.png).

## Known seeders

Post status shows **Known seeders: N+**: connected remote seeds plus this device when it is actively seeding the complete torrent. This is an observed lower bound; the network total is unknown. It is not a tracker or DHT population estimate.

An inactive or paused session, a missing active torrent, or a stale sample shows **Known seeders: — (not measured)** rather than zero. The visible post's label updates in place every five seconds using an existing torrent session. Viewing this status does not start a session, foreground service, discovery, or download.

## Share and open post links

Open a post and choose **Share link** to open **Share post links**. The dialog provides:

- **Copy NeverMute** and **Share NeverMute** for the post's NeverMute address.
- **Copy magnet** and **Share magnet** for its BitTorrent v2 magnet.
- **Copy both** and **Share both** when both link types are available.

Paste either URL into **Add Channel** on another device. The Android share sheet can also send a supported post link to NeverMute.

A NeverMute address resolves the signed pointer through the NeverMute discovery mechanism. A magnet identifies the torrent directly through its full v2 infohash and can be used with a BitTorrent v2-capable client. A generic torrent client downloads the package; displaying NeverMute feeds and verifying author signatures requires a compatible verifier.

The magnet becomes available after the post's torrent has been created and its infohash recorded. When no infohash exists, the dialog explains this and offers only the NeverMute address. **Opening the dialog, copying a link, and sharing a link do not automatically publish or announce a post.** The author or another replica must still seed the package.

NeverMute-generated magnets may carry an optional `x.nm` identity hint. The client checks that hint against the downloaded signed publication; it is not an alternative to signature or file-hash verification.

See [TESTING.md](TESTING.md) for verification results, remaining device checks, and local resource limits.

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
- `tools/`: optional desktop lookup and receive helpers.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): dependencies and licensing.

The [project README](../README.md) specifies the proposed network, discovery, package, and client behavior. This preview does not establish that every design requirement has completed device or network validation.
