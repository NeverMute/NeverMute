# Android preview verification

The installable preview targets Android phones and adaptive Samsung DeX windows. Samsung Galaxy S26 is the owner's physical validation device. This record separates automated checks, observed physical DeX use, and the device workflows still awaiting validation.

## Established verification baseline

The baseline verified on 2026-12-11 with JDK 21 and an Android 15 / API 35 x86-64 emulator includes:

- 22 JVM tests: 16 protocol tests and six application tests, including two Windows native-path normalization and traversal regressions.
- Eight Android instrumentation tests: the local walkthrough; channel/post creation, draft recovery, and long-article excerpts; folder/cache settings and channel selection; encrypted backup and signed ZIP round trips; two validation/retry regressions; actual public DHT publication; and native v2 torrent transfer.
- The native transport test used two independent sessions, downloaded only `config/`, `preview/`, and `README.json` without the content catalogue, then downloaded and verified the complete signed package.
- A signed pointer published by Android was independently retrieved by raw target and verified in a desktop process. Public receipts are in [verification/](docs/verification/). This generated test channel is not a permanently seeded demo.
- Android lint completed with zero errors and 20 warnings. No error baseline was used.
- The ARM64 APK passed signature verification and 16 KiB ZIP alignment checks. Its bundled ARM64 native library's load segments are also aligned to 16 KiB.

The baseline full run used `:core:test :app:testDebugUnitTest :app:lintDebug :app:connectedDebugAndroidTest` with the explicit emulator serial and `liveNetwork=true`; the Windows path regression checks were also run on the JVM. The public-network probe is skipped by default and refuses to modify a physical phone.

The preview.2 link-sharing, preview.3 status-counter, and preview.4 collapsible-pane checks are tracked separately below; these baseline counts do not include later checks.

## Observed Galaxy S26 and Windows transfer

The owner has run the preview on a physical Samsung Galaxy S26 in DeX and created a real publication. An independent Windows receiver found the signed pointer through the public DHT, downloaded the complete package, and verified **11 files totalling 52,752 bytes**.

The receiver checked the requested network, author, and search key against the signed pointer and package, as well as the public key, post index, lookup salt, package signatures, catalogue, and file hashes.

This establishes the exercised S26/DeX publication-to-Windows receive path. It does not establish complete channel-history availability, phone-to-phone transfer across separate networks, or sustained background seeding.

Still pending are physical phone-mode UI use and the complete DeX resize, keyboard, mouse, monitor-disconnection, and recovery matrix.

## Preview.2 link-sharing checks

The update provides separate NeverMute and magnet copy/share actions. Magnets use the full BitTorrent v2 infohash. The optional `x.nm` identity hint must match the downloaded signed post. Sharing must not trigger publication.

The preview.2 JVM run passed **33 tests**: 16 protocol tests, 11 link encoding/parsing and identity tests, and six application tests. It covers Unicode titles and query delimiters, malformed or conflicting magnet parameters, identity-hint mismatches, and the absence of an infohash.

The Android regression run passed **12 tests**, with the explicit public-network publication probe skipped by default. This includes five new checks for selectable/copyable links, both registered URI schemes, one-time incoming-link handling, cached navigation without a network job, and an existing owned key's continued ability to sign. Existing package, cache, backup, long-article, and native peer-transfer tests also pass. The navigation regression injects a repository update while a real pointer gesture is held; the pressed view remains valid until release.

A separate upgrade check installed preview.2 over preview.1 in the emulator. Both encrypted identity files retained the same checksums, and the restored existing identity successfully signed a challenge without consuming a post index. Android lint reports zero errors and 20 warnings. No physical S26 update or new phone-mode test is claimed by this emulator result.

## Preview.3 status counter

This update displays **Known seeders: N+** for the selected post. The count combines connected remote seeds and one local seed only while this device actively seeds the complete torrent. It is an observed lower bound, not a global tracker or DHT estimate. Inactive, paused, or stale measurements display **— (not measured)**.

The visible label updates in place every five seconds from an existing torrent session, without starting networking or saving observations to the repository. Pending samples are discarded after pause, session replacement, or an infohash change.

The preview.3 run passed **47 JVM tests** and **13 Android instrumentation tests**; the opt-in public publication probe was skipped. The native two-session test observed a connected remote seeder during an actual transfer, separately confirmed local full seeding, and checked pause/resume, handle removal, stop, and session epochs. The UI test kept an unpublished signed post unmeasured through a five-second sampling interval and Activity recreation without queuing a transfer. Snapshot and formatter checks cover stale results and changed or inactive sessions. Android lint reports zero errors and 20 warnings.

## Preview.4 collapsible lists

Wide windows have independent collapse and expand controls for posts and channels. A collapsed list occupies a 48 dp rail, and the preview takes the released width. Expanded proportions are retained; dividers next to a collapsed list are inactive. Medium windows support collapsing posts. Phone-sized windows keep sequential navigation with the saved collapse settings dormant.

The focused API 35 emulator test passed with actual window-size changes. It checks each list independently, both lists together, restored preview width, selected channel and post, Activity recreation, phone navigation, and the return to the saved wide layout. It also holds a real pointer gesture across a repository update to check that the collapse button remains attached until release. The fixture is synthetic and never published. Expanded and collapsed screenshots were inspected.

Verification passed **47 JVM tests**, **13 Android tests in the full regression run**, and the native transport test in a focused rerun after fixing its observation window; the opt-in public publication probe was skipped. The initial transport assertion could miss a very short loopback transfer. Its fixture now uses a bounded 32 KiB preview, a test-only bandwidth cap applied to local peer classes, and independent sampling; it observed a real connected remote seed and verified both selective and complete transfers. Production transport code is unchanged. Android lint reports zero errors and 20 warnings.

Physical S26 verification of these new controls remains pending.

## Build

Use JDK 17 or newer and Android SDK platform/build tools 35. The Gradle wrapper pins Gradle 8.14.3; Android Gradle Plugin is pinned to 8.9.3. Dependencies include Gson, Bouncy Castle, and FrostWire jlibtorrent Android 2.1.3.2.

```powershell
.\build.ps1 -JdkHome <JDK-directory> -AndroidSdk <Android-SDK-directory>
```

On Linux or CI, configure `JAVA_HOME` and the SDK location, then run:

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

The development APK is signed with the local Android debug key. Preserve the signing key to install future development updates without uninstalling. Keys and local tool paths are excluded from Git. See the [Android quickstart](README.md) for installation and sharing.

## Device workflow

1. Install the APK and open the explicitly local walkthrough.
2. Create an owned channel and verify that its root post is marked ready locally.
3. Prepare a post, attach files or an image, and inspect the generated package and preview.
4. Export and import a package. Altered signed files must be rejected.
5. Export an encrypted channel backup and restore it using its password.
6. Publish or retry a prepared package. Seeding and acknowledged DHT publication are separate states; network failures must remain visible.
7. Use Share link to copy or share a NeverMute address or, once an infohash exists, a magnet. Opening the sharing dialog must not publish the package.
8. Add either link type, refresh discovered history, load the file catalogue, and download selected content within its cache budget.
9. Inspect Known seeders while actively seeding, then pause transfers. Inactive or paused status must show not measured; simply opening a post must not start networking.
10. Change cache policies without deleting owned keys or publications.
11. In DeX, collapse each list using its upper-right **−** button, then restore it with **+** on the rail. Check both lists independently and together. Resize the window, use the mouse and keyboard, and disconnect the monitor while editing. Verify pane, draft, and selection restoration.
12. Repeat the navigation and editing workflows in phone mode on the physical device.

## Verification boundaries

Core JVM tests exercise cryptography, canonical encoding, package integrity, size limits, and malicious inputs. Android instrumentation exercises actual Android storage, application screens, and JNI torrent handling on an emulator. The owner's S26/DeX use and the independently verified Windows download provide additional physical-device and network evidence for the specific workflows described above.

The local client caps individual metadata JSON parsing at 16 MiB and torrent metadata at 2 MiB. These are reported local resource limits, not network-level restrictions on `content`. The first implementation publishes indices supported by Java `long`; larger protocol indices are currently unsupported locally.
