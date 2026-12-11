# NeverMute Android 0.1.0-preview.1

An installable, development-signed ARM64 preview for Android 9 or newer, intended for testing on the Samsung Galaxy S26 and in DeX.

Download **NeverMute-0.1.0-preview.1.apk** below, open it on the phone, and allow installation from the browser or file manager if Android asks. Start with **Open local walkthrough**, then **Create Channel** and **Create Post**. The walkthrough is a signed local example, not a public feed.

Implemented: owned channels and signed publications; public DHT discovery and native v2 torrent transport; subscriptions and folders; preview and optional content downloads; cache budgets; encrypted channel backups; signed package import/export; adaptive phone and wide-window layouts.

Verified: 20 JVM tests, eight Android 15 emulator tests, zero lint errors, preview-only and full-package transfer between two native sessions, and public DHT publication with independent desktop retrieval/signature verification. APK signature and 16 KiB alignment checks pass.

Physical S26/DeX behavior, transfers between phones on separate networks, and long-running background seeding still require device testing. Windows/Linux clients and the aggregator server remain planned. This preview uses the local Android development signing key; preserve encrypted channel backups before uninstalling.

Source: [Android implementation](https://github.com/NeverMute/NeverMute/tree/codex/android-preview/android). Build and verification details are in `android/README.md` and `android/TESTING.md`. The release tag identifies the exact source commit. `SHA256SUMS` verifies the APK download.
