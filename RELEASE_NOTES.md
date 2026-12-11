# NeverMute Android 0.1.0-preview.4

The post list and channel list can now be collapsed independently in a wide DeX window. Use the **−** button at the top right of either heading to collapse the list; use **+** on its narrow rail to restore it. The preview takes the freed space. The post list also supports collapsing in a medium-width, two-pane window.

Pane visibility and expanded widths are saved across window changes and app restarts. The selected channel and post remain selected. Phone-sized windows keep sequential navigation and always show the active screen, even when the corresponding wide-window pane was collapsed.

Install this APK over the previous version. The application ID and signing certificate are unchanged, so uninstalling is unnecessary and would remove local app data. Existing link sharing, seeder status, channel keys, and drafts remain available.

Automated emulator checks cover pane visibility, resizing, Activity recreation, and phone navigation. The owner previously confirmed DeX use on the S26; this update still needs a physical-device check of the new controls.

[Source and build instructions](https://github.com/NeverMute/NeverMute/tree/codex/android-preview/android). The release tag identifies the exact source commit. Use `SHA256SUMS` to verify the APK download.
