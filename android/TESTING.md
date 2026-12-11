# Android preview verification

The first installable preview targets Android phones and adaptive Samsung DeX windows. Samsung Galaxy S26 is the owner's physical validation device. Emulator verification does not establish physical DeX compatibility.

## Current preview status

Verified on 2026-12-11 with JDK 21 and an Android 15 / API 35 x86-64 emulator:

- 16 protocol JVM tests and four application JVM tests passed.
- Eight Android instrumentation tests passed: the local walkthrough; channel/post creation, draft recovery, and long-article excerpts; folder/cache settings and channel selection; encrypted backup and signed ZIP round trips; two validation/retry regressions; actual public DHT publication; and native v2 torrent transfer.
- The native transport test used two independent sessions, obtained metadata from a magnet, downloaded only `config/`, `preview/`, and `README.json` without the content catalogue, then downloaded and verified the complete signed package.
- A signed pointer published by Android was independently retrieved by raw target and verified in a desktop process. Public receipts are in [verification/](docs/verification/). This generated test channel is not a permanently seeded demo.
- Android lint completed with zero errors and 20 warnings. No error baseline was used.
- The final ARM64 APK passed APK signature verification and 16 KiB ZIP alignment checks. The bundled ARM64 native library's load segments are also aligned to 16 KiB.

The complete run used `:core:test :app:testDebugUnitTest :app:lintDebug :app:connectedDebugAndroidTest` with the explicit emulator serial and `liveNetwork=true`. The public-network probe is skipped by default and refuses to modify a physical phone.

Physical Galaxy S26/DeX behavior, phone-to-phone transfer across separate networks, and sustained background seeding remain to be tested. Emulator transfer and DHT receipts do not establish those results. See the [Android quickstart](README.md) for installation and build entry points.

## Build

Use JDK 17 or newer and Android SDK platform/build tools 35. The Gradle wrapper pins Gradle 8.14.3; Android Gradle Plugin is pinned to 8.9.3. Dependencies include Gson, Bouncy Castle, and FrostWire jlibtorrent Android 2.1.3.2.

```powershell
.\build.ps1 -JdkHome <JDK-directory> -AndroidSdk <Android-SDK-directory>
```

On Linux or CI, configure `JAVA_HOME` and the SDK location, then run:

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

The development APK is signed with the local Android debug key. Preserve the signing key to install future development updates without uninstalling. Keys and local tool paths are excluded from Git.

## Device workflow

1. Install the APK and open the explicitly local walkthrough.
2. Create an owned channel and verify that its root post is marked ready locally.
3. Prepare a post, attach files or an image, and inspect the generated package and preview.
4. Export and import a package. Altered signed files must be rejected.
5. Export an encrypted channel backup and restore it using its password.
6. Publish or retry a prepared package. Seeding and acknowledged DHT publication are separate states; network failures must remain visible.
7. Add a NeverMute link, refresh discovered history, load the file catalogue, and download selected content within its cache budget.
8. Change cache policies without deleting owned keys or publications.
9. In DeX, resize the window, use the mouse and keyboard, and disconnect the monitor while editing. Verify draft and selection restoration.

## Verification boundaries

Core JVM tests exercise cryptography, canonical encoding, package integrity, size limits, and malicious inputs. Android instrumentation exercises actual Android storage, application screens, and JNI torrent handling on an emulator. Public DHT reachability, external peer availability, and physical Samsung DeX behavior require their own observations.

The local client caps individual metadata JSON parsing at 16 MiB and torrent metadata at 2 MiB. These are reported local resource limits, not network-level restrictions on `content`. The first implementation publishes indices supported by Java `long`; larger protocol indices are currently unsupported locally.
