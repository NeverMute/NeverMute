# NeverMute Android 0.1.0-preview.2

Posts can now be shared using a standard **BitTorrent v2 magnet link** as an alternative to the NeverMute discovery address.

Install `NeverMute-0.1.0-preview.2.apk` over the previous preview. The package name and local signing certificate are unchanged, so Android keeps the installed channels and keys. The emulator upgrade test also checked retained encrypted identity files and use of the existing signing key.

Open a post and choose **Share link**. Copy or share the NeverMute address, the magnet link, or both. A real torrent infohash must exist before a magnet link is offered; sharing never publishes a post automatically. Paste one URL into **Add Channel**, or open a magnet using a BitTorrent client with v2 support.

NeverMute handles both incoming URI schemes. A verified cached publication opens locally, and rotating or recreating the Activity does not repeat link discovery. Magnet links fetch the supplied torrent hash directly; optional NeverMute identity hints are checked against the authenticated package before import.

The update includes the Windows torrent-path correction found during the actual S26-to-Lenovo transfer and the standalone receiver diagnostics. The owner has confirmed Samsung DeX use. Ordinary physical phone-mode testing and the full DeX resize/recovery matrix remain pending.

Source and build instructions: [Android source](https://github.com/NeverMute/NeverMute/tree/codex/android-preview/android). The release tag identifies the exact source commit. `SHA256SUMS` verifies this APK download.
