# Transport implementation notes

The preview uses `com.frostwire:jlibtorrent-android:2.1.3.2` from FrostWire's Maven repository. This AAR includes native libraries; its arm64 ELF `PT_LOAD` alignments were inspected and are all 16384 bytes. This checks alignment, not physical-device compatibility.

`TorrentEngine` creates real v2-only torrents and uses a native libtorrent session for seeding, metadata retrieval, and selective file downloads. Prefix requests such as `config/` and `preview/` do not select `content/`. Returned staging files are detached from newly added native torrent handles without requesting file deletion. Existing seeds are retained and copied to staging when reused.

`DhtClient` implements raw-target BEP 44 UDP get/put, allowing cold lookup without knowing the public key. It reconstructs the salt from the signed payload and verifies the key's author hash, target address, sequence policy, payload, and Ed25519 signature. Put returns only actual successful RPC acknowledgements. A missing value from responding nodes returns null; network failure is distinct. Bootstrap contacts are client transport settings, outside network configuration.

Local resource policies include a 2 MiB torrent metadata limit, preflight selected-file and metadata accounting, available-space checks, bounded lookup/transfer timeouts, cancellation, and monitoring of staging bytes. These client policies do not impose protocol-wide content limits.

The adapter deliberately bypasses two convenience paths in the pinned wrapper version:

- Metadata lookup creates a native `AddTorrentParams` with the full v2 `InfoHash`, uses upload mode while inspecting metadata, and explicitly connects supplied peer hints. It does not rely on `SessionManager.fetchMagnet`'s legacy hash/alert matching. Missing v2 piece layers are permitted while accounting for metadata; peer transfer and protocol verification still validate the requested data.
- Fresh selective downloads set `filePriorities` on `AddTorrentParams` before native addition. In 2.1.3.2, the `SessionManager.download` convenience path applies the requested priorities to an existing handle but does not reliably apply them when adding a new torrent. Setting them before addition prevents unintended content downloads.

Verification observed during integration:

- `DhtClientWireTest`: passed a JVM loopback UDP test for raw target retrieval, acknowledged put, and tampered-signature rejection.
- `TransportSmokeTest`: passed on the Android 35 x86_64 emulator in 7.241 seconds. It exercised the actual bundled JNI library, v2 torrent creation, two native sessions, direct loopback peer transfer, a preview-only download with no `content/index.json`, and a subsequent full download with package verification.
- The combined integration run passed all eight instrumentation tests, core tests, app JVM tests, and lint (zero lint errors). This includes the real Android publication probe; an independent desktop raw-target lookup also verified its public DHT pointer.
- These checks establish native loopback transfer and public DHT publication/lookup. Remote-peer content distribution remains dependent on reachable peers and network conditions. Physical Samsung Galaxy S26 installation and DeX behavior have not yet been verified.

The temporary native download and Java compilation research directory is not part of the application source.
