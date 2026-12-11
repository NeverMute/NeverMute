# NeverMute Android 0.1.0-preview.3

The selected post's preview now displays **Known seeders** alongside its publication status. The label updates every five seconds while the screen is active.

`2+` means at least two observed seeders: currently connected remote seeds, plus this device when it is actively seeding the complete torrent. This is an observed lower bound, not an exact global census of a trackerless P2P network. The detail line separates remote connections from local seeding.

`— (not measured)` appears when no current measurement is available, including inactive, paused, stopped, changed or stale sessions. This differs from an active observation of zero connected seeds. Opening the status does not start a session or a download. Observations are not saved as permanent publication metadata.

Install the APK over the previous version. The application ID and signing certificate are unchanged. After updating, open **Downloads → Resume all** if publication/seeding was paused, then open a post to see its current observation.

The preview retains NeverMute/magnet sharing and the existing phone/DeX layouts. The owner previously confirmed DeX use on the S26. This update's automated checks do not establish a new physical-device acceptance or an exact count of every seeder on the network.

[Source and build instructions](https://github.com/NeverMute/NeverMute/tree/codex/android-preview/android). The release tag identifies the exact source commit. Use `SHA256SUMS` to verify the APK download.
