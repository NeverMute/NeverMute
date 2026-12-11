# NeverMute

NeverMute is a project for a decentralized social network with the freedom to publish and choose information sources built into its architecture. Its goal is to eliminate centralized control over content storage and readers' access to posts from the authors they choose to follow.

NeverMute is built around a P2P torrent network for storing and distributing content. Posts are stored by network participants, removing dependence on a single server and its owner.

Distributed storage alone, however, is not enough. Content can remain available while disappearing from readers' view. An aggregator controls the news feed and can suppress a particular author's posts by excluding them from the feed or reducing their visibility. This is soft censorship: there is no formal ban, yet the connection between an author and their audience is controlled by an intermediary.

To address this problem, NeverMute uses the concept of **Reverse Blockchain**.

Each post contains its own search key and announces the search key for the next post. A reader who finds one post by an author can therefore find the next one and continue following the sequence without an aggregator's help.

A single discovered post thus becomes a starting point for following the author's future posts. An aggregator helps readers discover new sources, while continued access to a chosen source is provided by the structure of the posts themselves.

**Readers remain in control of which authors and sources they follow.**

The project is designed to include four components:

- **An Android client** for phone use and Samsung DeX, as the first client implementation target.
- **Desktop clients for Windows and Linux** following the same functional model.
- **An aggregator server** that can be deployed to search for posts and build feeds.
- **Documentation** covering the architecture, operating principles, and deployment of the system.

## Project website

The public-facing website is maintained in [site/](site/README.md). English is the source language; Russian, Spanish and Simplified Chinese pages are generated from the same template and checked translation catalogues. The website explains the idea, offers the current Android APK, and identifies future clients and server packages as planned. GitHub Pages deployment is configured in the website workflow; the repository owner must enable Pages once in Settings.

## Try the Android preview

An initial native Android client is implemented in [android/](android/). Version **0.1.0-preview.4** targets Android phones and resizable Samsung DeX windows. The ARM64 build is intended for the Galaxy S26; a universal development build also includes x86-64 for emulator testing.

To try it:

1. [Download the ARM64 APK](https://github.com/NeverMute/NeverMute/releases/download/android-v0.1.0-preview.4/NeverMute-0.1.0-preview.4.apk) and open it. Android may ask you to allow installation from the browser or file manager used to open it.
2. Choose **Open local walkthrough** to inspect a signed example without waiting for network discovery. It is explicitly labelled as local and has not been announced to the P2P network.
3. Choose **Create Channel**, enter a name and channel password, and inspect the generated root post marked **Ready locally**.
4. Choose **Create Post**, add text and optional files or an image, then select **Prepare signed post**. Inspect its preview, export the signed package, or save an encrypted channel backup through **Backup / Restore**.
5. Use **Publish / retry this package** for online publication. **Downloads** shows the actual queue state and offers pause and resume. Seeding, DHT publication, and successful retrieval by another peer are separate results.
6. Open **Share link** to copy or share the NeverMute address or a BitTorrent v2 magnet. Paste either link into **Add Channel** on another device, or send a supported link to NeverMute through the Android share sheet.
7. In DeX, resize the window to switch between one-, two-, and three-pane layouts. The wide layout places the preview on the left, posts in the middle, and channels on the right. Use **−** in either list heading to collapse it and **+** on its rail to reopen it; the preview takes the freed space.

A magnet becomes available after the torrent has been created and its full v2 infohash recorded. It requires a BitTorrent v2-capable client and a peer seeding the package. Copying or sharing a link does not publish or announce the post. NeverMute checks an optional `x.nm` identity hint against the downloaded signed publication.

Post status shows **Known seeders: N+**, an observed lower bound: connected remote seeds plus this device when it is actively seeding the complete torrent. It is not a global tracker or DHT estimate. Inactive, paused, or stale measurements show **— (not measured)**. The visible post's label updates in place every five seconds from an existing session; viewing it does not start networking.

The established verification baseline includes 22 JVM tests and eight Android emulator tests, covering local workflows, draft restoration, encrypted backups, actual v2 torrent transfer between two native sessions, preview-only retrieval, complete-package verification, and Windows path security. An Android-generated signed pointer was published to the public DHT and independently retrieved and verified by a desktop process. The owner has also used the app on a physical Galaxy S26 in DeX and created a real publication whose complete package was independently downloaded and verified on Windows: **11 files, 52,752 bytes**. Phone-mode UI checks and the complete DeX resize/input/monitor-disconnection matrix remain pending. See the [verification record](android/TESTING.md) for results and the preview.2 link-sharing and preview.3 status-counter checks.

This is a development preview. Full Windows/Linux clients and the aggregator server remain planned components; the Windows receiver used for verification is a command-line helper. See [Android source and build instructions](android/README.md), [testing and known limits](android/TESTING.md), and [third-party notices](android/THIRD_PARTY_NOTICES.md).

## Reverse Blockchain

This section describes the proposed Reverse Blockchain design. Its central property is that **an author can compute the search key for any of their posts in advance, before knowing its content. A reader obtains the search key for the next post from the preceding one.**

### 1. Network configuration

NeverMute starts with an immutable network configuration file. It defines the structure of posts: required fields, supported formats, size limits for previews and other data, and validation rules.

The file contains no server list. It describes the rules of the network itself.

The hash of the exact bytes of this file becomes the network identifier and the first component of every post's name:

```text
NetworkID = SHA256(exact canonical bytes of config/network.json)
```

Changing the configuration produces a different network identifier. Published rules therefore cannot be silently replaced: clients will detect a hash mismatch.

### 2. Author identifier

For the BEP 44-based discovery design described below, an author creates an Ed25519 key pair. The public key is intended for distribution, while the private key remains with the author.

The hash of the public key, encoded in a specified format, becomes the second component of the name:

```text
AuthorID = SHA256(raw_ed25519_public_key)
```

Together, `NetworkID` and `AuthorID` identify a channel in this version. Its immutable `config/channel.json` is repeated in every publication, and its hash is established by the root post. Beginning discovery also requires at least one post's `SearchKey`; the two identifiers alone do not provide a lookup starting point.

### 3. Channel secret and search keys

A secret is created once for each channel. It allows the author to compute a post's search key from its index.

The design distinguishes two values:

- **Channel salt**: a random value generated when the channel is created.
- **Channel secret**: a value derived from the password and salt and kept private.

The general scheme is:

```text
ChannelSecret = PasswordKDF(channel_password, channel_salt)

LookupInput(i) =
    UTF8("NeverMute/discovery/v1\0")
    || NetworkID_bytes
    || AuthorID_bytes
    || UInt64BE(i)

LookupSalt(i) = HMAC-SHA256(ChannelSecret, LookupInput(i))

SearchKey(i) = SHA1(
    author_public_key || LookupSalt(i)
)
```

`PasswordKDF` derives a secret from the password. The input uses one NUL byte after the domain string, two raw 32-byte identifiers, and an eight-byte unsigned big-endian index. This fixes the exact encoding used to derive each lookup salt.

The proposed `nevermute-v1` profile uses **Argon2id** for password-based secret derivation and **HMAC-SHA-256** for per-post lookup salts. This construction requires no additional random number generator after hashing. The default KDF parameters appear in [Network configuration and post format](#network-configuration-and-post-format). See [Argon2 — RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html) and [HMAC — RFC 2104](https://www.rfc-editor.org/rfc/rfc2104.html).

`LookupSalt(i)` is 32 bytes and is distinct from the channel salt used by `PasswordKDF`. The Ed25519 public key is 32 bytes; hashing its raw bytes concatenated with the lookup salt produces a 20-byte `SearchKey(i)`, which is also the address of the corresponding BEP 44 record. The lookup salt becomes public when included in that record. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

The channel salt may be public. To recover the sequence from the password, the channel salt must be preserved together with the `PasswordKDF` parameters; the same public key and network context must also be used. `ChannelSecret` is never published.

The author can compute `SearchKey(0)`, `SearchKey(1)`, or `SearchKey(1000000)` directly, without computing all preceding keys in sequence.

### 4. Post names and the root post

The three components form a post's logical name:

```text
NetworkID.AuthorID.SearchKey(i)
```

This name can also be used for the folder containing the post's content.

The first publication is the **root post**, with index `0`. Its signed `config/post.json` contains the author's public key and the hash of the immutable channel configuration. Channel identity and optional profile information live in `config/channel.json`; the feed presentation lives in `preview`, and extended material lives in `content`.

The root post also contains its own search key and announces the key for the next post:

```text
Root post, signed payload in config/post.json:
    index               = "0"
    kind                = "root"
    search_key          = SearchKey(0)
    next_search_key     = SearchKey(1)
    public_key          = author's public key
    channel_config_hash = SHA256(config/channel.json)
```

The author can announce `SearchKey(1)` before writing the next post: its address is derived from the channel secret, public key, network context, and post index, independently of the post's content.

### 5. Continuing the sequence

When creating post `i`, the author computes two values:

```text
SearchKey(i)      — used in the current post's name
SearchKey(i + 1)  — announced as the next post's search key
```

This produces the following sequence:

```text
Post 0 announces the search key for post 1
Post 1 announces the search key for post 2
Post 2 announces the search key for post 3
...
```

A reader who finds any post obtains the search key for the next one. Combined with the already known `NetworkID` and `AuthorID`, this key provides the next post's full logical name.

If the next post has not yet been published, the client saves its name and periodically repeats the lookup.

**The author knows the secret and can compute the entire sequence. The reader follows published announcements independently of a news aggregator.**

### 6. Verifying authorship

Every post has an independently signed `config/post.json` that authenticates its identity, current and next search keys, config files, preview files, and content-index descriptor. A signed root `README.json` authenticates the package through file hashes and the content catalogue. These complementary manifests allow a feed server to verify the bounded feed representation while a full client verifies the complete publication.

The client checks that the post conforms to the network configuration, that the public key's hash matches `AuthorID`, and that the signature is valid. This BEP 44-based design uses **Ed25519** for the author's key pair and signatures. See [RFC 8032](https://www.rfc-editor.org/rfc/rfc8032.html).

Both signed manifests include the author's public key. This lets a client verify authorship without first locating the root post. Agreement of the immutable channel configuration with the root can be confirmed separately.

### 7. Connecting logical names to torrents

The implementation needs a separate discovery mechanism. Standard BitTorrent DHT finds peers using a known `infohash`; a file or folder name alone does not provide this lookup. See [BEP 5](https://www.bittorrent.org/beps/bep_0005.html).

The architecture therefore needs the following sequence:

```text
NetworkID.AuthorID.SearchKey(i)
                ↓
    Signed BEP 44 record at SearchKey(i)
                ↓
             infohash
                ↓
       Download via BitTorrent
```

The search name of a future post is known in advance. Its mapping to a specific torrent is established when the post is published. The proposed mechanism is described in [Decentralized discovery](#decentralized-discovery).

## Decentralized discovery

NeverMute's proposed discovery mechanism uses **signed records in the BitTorrent DHT through BEP 44**. Each record maps a NeverMute post name to its torrent's `infohash`. A related use of signed torrent pointers is described in [BEP 46](https://www.bittorrent.org/beps/bep_0046.html).

To allow discovery using only `NetworkID.AuthorID.SearchKey`, the search key is itself the address of the corresponding DHT record.

### 1. The search key as a record address

In BEP 44, the address of a signed record is derived from an Ed25519 public key and an additional salt:

```text
DHTTarget = SHA1(author_public_key || salt)
```

A `get` request accepts this target address, so a client can begin a lookup knowing only `DHTTarget`. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

NeverMute derives the address as follows:

```text
LookupInput(i) =
    UTF8("NeverMute/discovery/v1\0")
    || NetworkID_bytes
    || AuthorID_bytes
    || UInt64BE(i)

LookupSalt(i) = HMAC-SHA256(ChannelSecret, LookupInput(i))

SearchKey(i) = SHA1(
    author_public_key || LookupSalt(i)
)
```

`LookupSalt(i)` is a 32-byte value computed by the author for a particular post. It is distinct from the channel salt used to derive the channel secret from a password.

Hashing uses the raw bytes of the public key and lookup salt. In a post's name, the resulting search key can be represented in hexadecimal:

```text
NetworkID.AuthorID.SearchKey(i)
```

The author can compute the address of any future post in advance. Neither the post's content nor its torrent is needed.

### 2. What the record contains

After preparing a post, the author creates its torrent and obtains the `infohash`. The author then constructs a small pointer.

An illustrative representation of its payload is:

```text
value = {
    protocol:     "NeverMute/lookup/v1",
    network_id:   NetworkID,
    author_id:    AuthorID,
    search_key:   SearchKey(i),
    post_index:   decimal_string(i),
    lookup_salt:  LookupSalt(i),
    torrent_type: "bittorrent-v2",
    infohash:     full torrent infohash
}
```

The torrent type is explicit. For example, a full BitTorrent v2 `infohash` is 32 bytes long. See [BEP 52](https://www.bittorrent.org/beps/bep_0052.html).

The author signs the pointer using BEP 44's prescribed encoding. The record includes the public key, signature, sequence number `seq`, and payload `value`. The encoded payload must fit within 1000 bytes, so the post itself, previews, and attachments remain in the torrent. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

### 3. Publishing a pointer

Publication proceeds in the following order:

1. The author computes `LookupSalt(i)` and `SearchKey(i)`.
2. The author prepares the payload and content catalogue, then signs `config/post.json` and the root `README.json`, including the announcement of `SearchKey(i + 1)` in the post description.
3. The author creates the torrent and begins seeding it.
4. The author constructs and signs the pointer to the resulting `infohash`.
5. The client publishes the pointer in the DHT under `SearchKey(i)`, using `LookupSalt(i)` as the record's salt.

The client replicates the record across several suitable DHT nodes. The particular nodes storing it may change as participants join and leave.

### 4. Finding a torrent

The reader has:

```text
NetworkID.AuthorID.SearchKey(i)
```

The client uses the third component as the lookup target:

```text
get(target = SearchKey(i))
```

DHT nodes return either a matching record or contacts for nodes closer to the target address. This is an address-based lookup that requires no scan of all posts. The underlying routing is described in [BEP 5](https://www.bittorrent.org/beps/bep_0005.html).

The full sequence is:

```text
NetworkID.AuthorID.SearchKey(i)
                ↓
   DHT lookup using SearchKey(i)
                ↓
          Signed pointer
                ↓
             infohash
                ↓
     Discovery of torrent peers
                ↓
         Download the post
```

No aggregator participates in this sequence.

### 5. Validating the result

A response is not trusted merely because it was found. The client checks:

- That `network_id`, `author_id`, and `search_key` match the requested name.
- That the hash of the returned public key matches `AuthorID`.
- That the record's address is correct: `SHA1(public_key || value.lookup_salt) == SearchKey(i)`.
- That the BEP 44 signature is valid.
- That the torrent type, `infohash` length, and other fields are allowed.

The public key arrives with the response, so it does not need to be recovered from `AuthorID`.

The lookup salt is deliberately included inside `value`: a standard BEP 44 response does not return it as a separate field. This lets the client reconstruct the inputs needed to verify the address and signature. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

After obtaining the required files, the client verifies the post description, identity, search key, index, and compliance with the network configuration. A feed server retrieves and validates `config` and `preview`; a full client additionally validates the package manifest, content catalogue, and downloaded content.

A discovery node can supply a pointer, while the reader's client determines whether to accept it through these checks.

### 6. Keeping pointers available after the author disconnects

Readers and archival nodes retain validated pointers. Any of them can republish the original signed record without the author's private key. They cannot change its contents while preserving a valid signature.

The author and interested readers periodically republish pointers to keep them available in the DHT. This procedure is also described for torrent pointers in [BEP 46](https://www.bittorrent.org/beps/bep_0046.html).

Two separate tasks are involved:

- Keeping the pointer available so that the `infohash` can be found.
- Keeping torrent peers available with copies of the content.

Both are required for a post to remain accessible.

### 7. Versions and conflicting pointers

The proposed rule for NeverMute's first version is: **one search key corresponds to one immutable post**. Each post has a separate record with `seq = 1`.

This is a NeverMute rule. BEP 44 itself allows an author to update a record by increasing `seq`. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

If a client discovers conflicting pointers with valid author signatures for the same name, it must preserve evidence of the conflict and make it visible to the reader. A signature establishes authorship; establishing a unique authorial version requires a separate rule. A previously validated post must not be silently replaced by a new target.

### 8. Initial connectivity and availability limits

For its first connection, a client needs at least one reachable DHT contact. Contacts may come from the application's changeable settings, a saved routing table, or information supplied by the user.

These contacts remain outside the immutable network configuration. Initial nodes help establish connectivity; posts are validated independently of them.

An empty result means **"the pointer could not be found at this time."** It does not prove that the post does not exist. The client retains the address and retries the lookup.

This design removes the need for an intermediary between a reader and a chosen author. Availability still depends on active nodes, retained copies, and network connectivity.

Before implementation, the chosen library must be checked for support for BEP 44 lookups directly by `target`. The scheme described here is valid at the protocol level, but its operation in a specific client has not yet been verified.

## Network configuration and post format

This section defines the proposed `nevermute-v1` publication format. A publication has three directories — `config`, `preview`, and `content` — and a signed root package manifest named `README.json`.

The network configuration sets **independent limits** for the `config` directory, the root `README.json`, and the `preview` directory. Their proposed defaults are **32 KiB, 32 KiB, and 128 KiB**, respectively. The `content` directory has no protocol-level size or file-count limit.

Material that does not fit within the bounded sections belongs in `content`, with authenticated references from the bounded metadata. Required service fields must still fit within their section's limit.

### 1. Encoding and common values

All service JSON files use UTF-8 without a BOM and the JSON Canonicalization Scheme (JCS). Published files contain the exact canonical bytes, without indentation or a trailing newline. Duplicate property names are rejected, and Unicode strings are preserved without automatic normalization. See [RFC 8785](https://www.rfc-editor.org/rfc/rfc8785.html).

Illustrative examples below are indented for readability; actual files are canonicalized before publication.

Binary values in JSON use lowercase hexadecimal:

| Value | Encoded length |
|---|---:|
| Network and author identifiers, public key, lookup salt, SHA-256 file hash | 64 characters |
| Current and next search keys | 40 characters |
| Ed25519 signature | 128 characters |

Cryptographic operations use decoded raw bytes.

Post indices are canonical decimal strings without leading zeroes, except for `"0"`. The proposed range is `0` through `2^64 - 2`, leaving room for the next index. File sizes are also canonical nonnegative decimal strings. This avoids precision loss when exchanging large values through JSON. See [RFC 7493](https://www.rfc-editor.org/rfc/rfc7493.html).

Directory limits are measured as the sum of the exact byte lengths of all files within the directory, including JSON and signatures. The README limit applies to the complete root `README.json`, including its signature.

### 2. Network configuration

The immutable `config/network.json` defines the supported protocol profile, cryptographic suite, service-file schemas, limits, and preview formats. It contains no server list.

A proposed default configuration is:

```json
{
  "protocol": "nevermute",
  "config_version": 1,
  "profile": "nevermute-v1",
  "name": "NeverMute",
  "serialization": "jcs-utf8",
  "crypto_suite": "ed25519-sha256-hmacsha256-bep44-v1",
  "torrent_type": "bittorrent-v2",
  "post_types": ["root", "post"],
  "channel_kdf": {
    "algorithm": "argon2id",
    "version": 19,
    "memory_kib": 65536,
    "iterations": 3,
    "parallelism": 4,
    "salt_bytes": 16,
    "output_bytes": 32
  },
  "limits": {
    "config_bytes": 32768,
    "readme_bytes": 32768,
    "preview_bytes": 131072
  },
  "preview": {
    "formats": ["image/webp", "image/jpeg", "image/png"],
    "static_images": true,
    "title_codepoints": 160,
    "short_codepoints": 200,
    "long_codepoints": 800,
    "description_bytes": 8192,
    "text_bytes": 40960,
    "images": {
      "small": {
        "max_width": 160,
        "max_height": 160,
        "max_bytes": 8192
      },
      "medium": {
        "max_width": 320,
        "max_height": 320,
        "max_bytes": 24576
      },
      "large": {
        "max_width": 640,
        "max_height": 640,
        "max_bytes": 49152
      }
    }
  }
}
```

`config_bytes` and `readme_bytes` are separate parameters. Their default values are equal, but changing one does not implicitly change the other.

The profile identifies a specification already understood by the client. It defines required fields, validation, path rules, and signature formats. Configuration selects supported options and limits; it supplies no executable code, external validation services, or remotely loaded schemas. An unknown profile is reported as unsupported.

The profile fixes SHA-256 for network identifiers, author identifiers, and file hashes; Ed25519 for signatures; HMAC-SHA-256 for lookup salts; and the BEP 44 SHA-1 target formula.

The Argon2id settings shown above use the 64 MiB option described in [RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html). Actual desktop and Android performance remains to be measured.

```text
NetworkID = SHA256(exact canonical bytes of config/network.json)
```

The configuration contains no copy of its own `NetworkID`. Every publication includes the same file. Changing any configuration value creates a different network identifier and therefore a different group of channels. The client's Create Network workflow produces this new configuration without migrating existing channels.

### 3. Publication layout

```text
NetworkID.AuthorID.SearchKey/
|
+-- README.json
|
+-- config/
|   +-- network.json
|   +-- channel.json
|   +-- post.json
|   +-- links.json
|
+-- preview/
|   +-- preview.json
|   +-- small.webp
|   +-- medium.webp
|   +-- large.webp
|   +-- text.md
|
+-- content/
    +-- index.json
    +-- any additional files and subdirectories
```

Image extensions reflect the selected allowed format. Image variants may be absent for a text-only post; when an image is provided, all three variants are included.

The outer directory name is useful for people. Clients establish identity by checking signed fields and hashes.

### 4. The config directory

The four required files together must fit within `config_bytes`.

**`network.json`** contains the immutable network configuration.

**`channel.json`** contains the immutable channel configuration. Its required identity fields are `protocol` (`"NeverMute/channel/v1"`), `network_id`, `author_id`, `public_key`, and `root_search_key`. An author may add an optional channel `name`, `description`, and references to extended information.

The exact same canonical channel file is repeated in every post:

```text
ChannelConfigHash = SHA256(exact bytes of config/channel.json)
```

The root post establishes this hash. Once a reader has the root or a previously verified channel configuration, subsequent posts must retain the same hash. A reader starting from an arbitrary post can verify the author's signature immediately and confirm agreement with the root later. The pair `NetworkID.AuthorID` identifies a channel in this version.

Extended channel information may live in `content`. Any reference included in the immutable channel configuration is also immutable and must resolve to the same bytes; referenced local files are included in each package that declares them. Local display names, folders, subscriptions, and cache policies are device settings and do not modify `channel.json`.

**`post.json`** is an independently signed description of the current post. Its `signed` object contains:

- `protocol`: `"NeverMute/post/v1"`.
- `network_id`, `author_id`, and `public_key`.
- `index` and `kind`.
- `search_key`, `lookup_salt`, and `next_search_key`.
- `channel_config_hash`.
- `config_files`: file descriptors for `network.json`, `channel.json`, and `links.json`.
- `preview_files`: file descriptors for every file present in `preview`.
- `content_index`: the descriptor of `content/index.json`.

The outer object contains only `signed` and `signature`. All listed fields are required. The declared channel hash must equal the hash in the corresponding `config_files` entry.

`kind = "root"` is equivalent to `index = "0"`; ordinary posts use `kind = "post"` and a positive index. For the root post, `search_key` must equal `channel.json`'s `root_search_key`. The next search key is required even when the next post has not yet been written.

Optional `created_at` is an author-declared UTC timestamp and does not establish publication order. Optional `extensions` contains passive signed metadata with no authority to alter validation rules. Unknown fields outside designated extension objects are rejected for this profile.

**`links.json`** contains `protocol: "NeverMute/links/v1"`, an obligatory `root` reference, and a `previous` array. References use a decimal-string `index` and `search_key`; the network and author are inherited from the current post.

The root reference has index `"0"` and must match `channel.json`'s `root_search_key`. Each previous reference has a unique index below the current post's index. The root post has an empty `previous` array and a logical reference to itself.

The author chooses how many preceding posts to include. For example, post `100` may reference the root and posts `76` through `99`. These references occupy the same config budget as the other metadata. A longer history can be placed in `content` and referenced through a file descriptor.

Root references use logical NeverMute addresses, avoiding a requirement to embed the root torrent's own `infohash` in itself.

### 5. The preview directory

The preview directory contains the information used to build a news feed. Its complete contents must fit within `preview_bytes`.

An illustrative `preview/preview.json` is:

```json
{
  "protocol": "NeverMute/preview/v1",
  "title": "Post title",
  "short_preview": "A short summary for compact feeds.",
  "long_preview": "A longer summary for expanded cards.",
  "images": {
    "small": "small.webp",
    "medium": "medium.webp",
    "large": "large.webp"
  },
  "article": {
    "path": "text.md",
    "representation": "full"
  }
}
```

The title and summaries are required strings; summaries may be empty. Their limits count Unicode code points rather than words. The defaults are 160 for the title, 200 for the short preview, and 800 for the long preview.

`images` is either empty or identifies all three variants. Image paths are direct filenames within `preview`. The actual encoded format, dimensions, frame count, and byte size must satisfy the network configuration. Maximum dimensions preserve flexibility in aspect ratio.

`text.md` is required and contains the article in UTF-8 Markdown; it may be empty when there is no article text. Markdown rendering must not execute embedded HTML or scripts.

The proposed budget is:

| Preview material | Maximum |
|---|---:|
| Small image | 8 KiB |
| Medium image | 24 KiB |
| Large image | 48 KiB |
| `preview.json` | 8 KiB |
| `text.md` | 40 KiB |
| **Entire preview directory** | **128 KiB** |

All per-file and directory limits apply simultaneously.

When the full article does not fit, the original goes in `content`. The bounded `text.md` contains an excerpt or shorter edition. In that case, `article.representation` is `"excerpt"`, and `article.full_text` is a file descriptor pointing to the complete article in `content`. Clients label this distinction explicitly.

Longer descriptions and other material that exceed the preview budget also belong in `content`, referenced by authenticated descriptors. They do not enlarge the bounded feed representation.

### 6. The content directory and file catalogue

The `content` directory may contain arbitrary files and subdirectories. The protocol imposes no maximum on its total size, individual file size, or number of files. Feed servers do not download this directory; user clients fetch selected material.

To keep the root README bounded regardless of the file count, the full content catalogue is stored in `content/index.json`:

```json
{
  "protocol": "NeverMute/content-index/v1",
  "files": [
    {
      "path": "content/article.md",
      "size": "184320",
      "sha256": "<SHA-256 of the exact file bytes>"
    }
  ]
}
```

Every other regular file under `content` appears exactly once. The index excludes itself. Its own path, size, and hash are authenticated directly by the signed `content_index` descriptors in `post.json` and the root `README.json`. An empty content directory has an index with an empty `files` array.

The index has no protocol-level size limit. This moves catalogue growth into `content` while retaining a fixed-size authenticated reference in the bounded headers.

A file descriptor has three required fields: package-relative `path`, decimal-string `size`, and lowercase-hex `sha256`. References to the same file must agree on all three.

Paths use `/` separators, remain within their designated directory, and contain no empty, `.`, or `..` segments, absolute paths, backslashes, or NUL characters. Symbolic links are excluded. Clients handle platform-specific filename restrictions safely when storing files locally. File contents and formats remain unrestricted in `content`; downloading a file does not authorize executing it.

### 7. The bounded root README

The root `README.json` is a signed package manifest. Its complete byte length must not exceed `readme_bytes`, independently of the config directory's size.

Its `signed` object contains:

- `protocol`: `"NeverMute/package/v1"`.
- `network_id`, `author_id`, and `public_key`.
- `index`, `search_key`, and `channel_config_hash`.
- `files`: descriptors for every file in `config` and `preview`, including the signed `config/post.json`.
- `content_index`: the descriptor of `content/index.json`.

The outer object contains only `signed` and `signature`. The root README excludes itself from its file list.

The two `content_index` descriptors — in `post.json` and `README.json` — must be identical. Shared identities and file descriptors must also agree.

The resulting authentication chain is:

```text
Signed root README.json
    |
    +-- hashes of every config and preview file
    |
    +-- hash of content/index.json
                |
                +-- hashes of all remaining content files
```

Every file is authenticated directly or through the signed hash of the content index. The full list of content-file hashes stays in `content`, so adding content files does not force the root README beyond its limit.

Additional descriptions or inventories that do not fit in the root README belong in `content`, referenced through the catalogue. Required manifest fields must remain within the README budget.

### 8. Signatures and publication order

Both `post.json` and `README.json` use the envelope `{"signed": {...}, "signature": "..."}`. Their signatures cover every field of `signed` using pure Ed25519:

```text
Message = DomainBytes || UTF8(JCS(signed))
signature = Ed25519.Sign(private_key, Message)
```

The exact domain bytes are:

```text
config/post.json: UTF8("NeverMute/post/v1\0")
README.json:      UTF8("NeverMute/package/v1\0")
```

Here `\0` denotes one NUL byte. The signature field is outside the signed object.

To avoid circular hashes, construction proceeds in this order:

1. Prepare the content payload and compute its file hashes.
2. Create `content/index.json` and compute its hash.
3. Prepare `network.json`, the unchanged `channel.json`, `links.json`, and all preview files.
4. Create and sign `config/post.json`.
5. Create and sign the bounded root `README.json`.
6. Create the torrent, obtain its `infohash`, and publish the signed DHT pointer.

Neither signed file contains its own hash. The post description contains no hash of the root README; the content index contains no hash of itself. The torrent's own `infohash` is kept in the external DHT pointer.

### 9. Validation and partial downloads

A client checks the known protocol profile, canonical encoding, required fields, value formats, safe paths, and applicable size limits. It verifies:

```text
SHA256(network.json bytes) == NetworkID
SHA256(raw_public_key) == AuthorID
SHA1(raw_public_key || raw_lookup_salt) == SearchKey
```

It then verifies the post signature, the declared config and preview hashes, and agreement with the signed DHT pointer. When the previous post is known, it also checks the same network and author, an index increase of one, and the previous post's announced next key.

A feed server can validate `config/post.json` and all config and preview files without downloading `content/index.json`, any other content payload, or the full root package manifest. It therefore confirms the feed representation, not the entire publication.

A full client also verifies the root README, its agreement with `post.json`, and the content index hash. It compares the complete declared file set with the torrent tree: the root README, declared config and preview files, the content index, and every indexed content file must account for the package exactly. Each downloaded file must match its declared size and SHA-256.

Missing root or previous posts do not invalidate an independently verifiable current post. The reader cannot recompute the author's secret PRF; it checks the published lookup salt against the current address. The next key remains a signed announcement until the next post is available.

Clients distinguish a verified feed representation, verified package metadata, partially downloaded content, fully verified publication, unsupported profile, and conflicting signed versions. Local disk or traffic limits can leave a valid publication undownloaded.

### 10. Metadata availability and resource limits

The bounded sections have explicit network limits:

```text
config/       <= config_bytes
README.json   <= readme_bytes
preview/      <= preview_bytes
content/      has no protocol-level size or file-count limit
```

Clients enforce their own parser and resource limits before processing untrusted data. An unknown profile or a local resource refusal is reported separately from a demonstrated protocol violation.

The content index belongs to the unbounded content directory. Torrent metadata may also grow with the number of files. Consequently, the config, README, and preview limits do not impose a fixed limit on all torrent metadata traffic. The BitTorrent v2 file tree is part of the torrent metadata. See [BEP 52](https://www.bittorrent.org/beps/bep_0052.html).

Feed servers avoid downloading content payloads and the full content catalogue. Support for selective retrieval and the BEP 44 lookup path still needs to be verified in the chosen client library.

## Android client and Samsung DeX

Client development starts with **Android with Samsung DeX support**. Windows and Linux clients are planned to provide the same functional model for channels, publishing, subscriptions, and caching.

This section describes the client design baseline. An initial implementation is available in [android/](android/); its current verification status, including observed Galaxy S26/DeX use and remaining device checks, is summarized in [Try the Android preview](#try-the-android-preview).

### 1. Main interface

In a wide DeX window, the interface has three panes:

```text
+----------------------------+------------------+-------------------+
|                            |                  | Channels & folders|
| Selected post preview      | Posts in the     |                   |
|                            | selected channel | Work              |
| Title                      |                  |   Channel A       |
| Image                      | Post 100         |   Channel B       |
| Summary                    | Post 99          | Personal          |
| Article text               | Post 98          |   My channel      |
| Content file list          | ...              |                   |
|                            |                  |                   |
+----------------------------+------------------+-------------------+
```

The narrow channel tree is on the right, the post list is in the middle, and the widest preview pane is on the left. Pane widths are adjustable. The post and channel lists have independent **−** buttons in their upper-right corners. Collapsing either list leaves a narrow rail with a **+** button and expands the preview. Visibility and expanded widths are saved across window changes and app restarts.

Selecting a channel updates its post list. Selecting a post opens its preview. List entries show the title, post index, read state, and local availability.

On a phone, the same areas become sequential screens:

```text
Channels -> Channel posts -> Post preview
```

Back navigation preserves the selected items and scroll positions. A medium-width window shows preview and posts together, with the same collapse control for posts; the channel list is available through navigation. Phone-sized windows always show the active screen, regardless of the saved wide-window collapse settings.

The layout follows the **current window size**, including a small window inside DeX. This follows Android's guidance for resizable desktop windows. See [Android: Support desktop windowing](https://developer.android.com/develop/ui/compose/layouts/adaptive/support-desktop-windowing).

### 2. Main menu

| Command | Purpose |
|---|---|
| **Select Channel** | Select a channel already added to this device |
| **Add Channel** | Follow a channel using a discovered post or link |
| **Create Network** | Create a new network configuration |
| **Create Channel** | Create an owned channel |
| **Create Post** | Create a post in the selected owned channel |
| **Channel Settings** | Configure its folder, cache policy, and content downloads |
| **Downloads** | Open the download and seeding queue |
| **Backup / Restore** | Back up or restore an owned channel |

There is no separate global `Select Network` command. An existing channel determines its network. When creating a channel, the network is selected within that workflow.

`Create Post` is offered when an owned channel is selected. Publishing requires access to the matching private key.

### 3. Channels and folders

The device keeps owned channels and followed channels. The tree distinguishes them with **My channel** and **Following** labels.

Users can:

- Create folders and nested folders.
- Move channels between folders.
- Set local folder names and channel display names.
- Remove a subscription from the device.

This organization is local. Moving a channel or changing its local display name does not alter its published configuration.

Removing a subscription and clearing its cached files are separate actions.

### 4. Creating a network and channel

`Create Network` opens a form for the supported network parameters: name, limits, image formats, and other settings defined by the protocol profile.

The user can start from the default configuration or a copy of an existing one. On saving, the client canonicalizes the JSON and computes the new `NetworkID`.

Existing channels retain their original configuration. The new network becomes available in the channel-creation workflow.

`Create Channel` proceeds through these steps:

1. Select a network.
2. Enter the channel's public information.
3. Generate a unique Ed25519 key pair.
4. Create the channel secret and recovery data.
5. Construct the immutable `channel.json`.
6. Prepare the root post with index `"0"`.

Channel information can be edited before the root post is finalized. Publication establishes the immutable channel configuration.

The client offers an encrypted backup containing the signing key and the data needed to recover search keys. The channel password alone does not recover an independently generated Ed25519 private key.

A locally created channel and a published root post have separate visible states.

### 5. Adding a followed channel

`Add Channel` accepts:

- A link to any post in the channel.
- A link to its root post.
- An imported publication package.
- An **Add Channel** action on an already opened post.

The client validates the publication and extracts its identifiers, public key, channel configuration, and root address. It then offers a folder and cache policy.

**`NetworkID` and `AuthorID` alone are insufficient to begin discovery under the current protocol.** At least one `SearchKey` is needed. A discovered post supplies that starting point.

After the channel is added, the client explores history links, the root post, and transitions through `next_search_key`. This provides access to discoverable publications without automatically downloading the entire history.

The list represents **posts known to this client**. If part of the history is unavailable, the interface reports the gap and continues discovery. An empty DHT result does not establish that the history is complete.

### 6. Creating and publishing a post

The owned-channel editor contains:

- A title.
- Short and long summaries.
- The article text.
- An image used to generate three preview variants.
- Content files and directories.
- The number of previous-post links to include.

The editor shows the reader-facing preview and the current storage budgets:

```text
Config:    used / allowed
README:    used / allowed
Preview:   used / allowed
Content:   total size of the attached files
```

The client prepares image variants, service JSON files, and the content catalogue automatically. Material exceeding the bounded sections goes into `content` with authenticated references. A shortened article is clearly marked and linked to its complete version.

Drafts are saved automatically and remain available after closing the editor or switching between phone and DeX modes.

When publishing, the client:

1. Validates the structure and limits.
2. Allocates and persists the post index and search keys.
3. Creates the file catalogue.
4. Signs the post description and root README.
5. Builds the torrent package.
6. Queues seeding and publication of the DHT pointer.

The interface distinguishes these states:

```text
Draft -> Prepared and signed -> Seeding -> DHT pointer published
```

A signed package is fixed. A retry uses the same package and index.

**Additional announcements intended to attract new readers remain a future feature.** Publishing the DHT pointer is part of the already specified address-based discovery mechanism.

For the first version, one active publishing device per channel is proposed. This prevents a phone and computer from independently assigning the same index to different posts. Transfer of publishing control and coordinated publishing from multiple devices remain to be defined. Phone mode and DeX mode on the same Android device use the same publishing state.

### 7. Per-channel caching

Each channel has its own cache policy.

| Policy | Behavior |
|---|---|
| **No persistent post cache** | Retrieve the selected publication for the current viewing session |
| **Latest N known posts** | Retain service files and previews for discovered posts with the highest indices |
| **Retain for D days** | Remove cached data after the configured retention period |
| **All known posts** | Retain discovered publications within the disk budget |

Service data includes the configurations and information needed to validate and display posts. Immutable configurations can be reused across publications.

A minimal subscription record — identifiers, starting address, settings, and pinned configuration — persists independently of the post-cache policy.

Retention age is measured from the local download timestamp. The author's declared date may be displayed, but does not control disk eviction.

**Automatic caching of `content` is a separate option and is off by default.**

When enabling it, the user configures:

- The maximum automatically cached size of one post.
- The application's overall cache budget.
- Allowed connection types, such as Wi-Fi only.

The per-post budget includes service metadata, the content catalogue, partial downloads, and temporary files. Known sizes are checked before downloading, and actual usage is monitored during transfer. These are local storage policies; they do not impose network-level limits on `content`.

If automatic downloading cannot fit within the budget, the preview remains available and the content download pauses with an explanation. The user can select individual files manually, subject to the chosen storage destination and available space.

When the overall cache is full, data outside the selected retention policy is removed first. If sufficient space is still unavailable, automatic downloads stop.

Keys, drafts, owned publications, backups, and files explicitly saved by the user have a separate lifecycle and are not removed by ordinary cache cleanup.

### 8. Viewing and downloading content

Opening a post retrieves its bounded reading representation. The preview pane displays the title, images, summaries, and `text.md`.

For `content`, the interface shows available file information: name, size, and download state. The content catalogue itself may need downloading, and its size counts toward the budget.

The user can:

- Download one file.
- Download selected files.
- Download all content in the post.
- Pause or cancel a transfer.
- Save a file to a chosen location.
- Remove a locally cached copy.

The client verifies downloaded file sizes and hashes. **Preview verified**, **Some files downloaded**, and **Publication fully verified** are distinct states. Catalogue entries are trusted only after their catalogue hash has been verified against the signed descriptor.

Attachments and save destinations are selected through Android's system file interface. A user-exported file is separate from the disposable cache. See [Android: Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files).

### 9. Samsung DeX requirements and physical validation

Phone mode and DeX use **the same channels, keys, drafts, settings, and transfer queue**.

The client supports:

- Resizing, minimizing, and maximizing its window.
- Mouse input, wheel scrolling, and context menus.
- Keyboard navigation, visible focus, and shortcuts.
- Text selection, copying, and pasting.
- Retaining the selected post and draft when a monitor is connected or disconnected.

These requirements follow Samsung's guidance for DeX applications: resizable windows, keyboard and mouse input, and handling runtime configuration changes. See [Samsung: Optimizing your app](https://developer.samsung.com/samsung-dex/modify-optimizing.html).

The transfer queue exists independently of the open screen. Transfers provide progress, pause, cancellation, and recovery after interruption.

Continuous background seeding cannot be guaranteed on Android. The OS restricts background work, including the duration of certain data-transfer services. The client must show the actual seeding state and resume work correctly. See [Android: Foreground service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout).

**A Samsung Galaxy S26 with DeX is the initial physical validation device.** The owner has used the app in DeX and created a publication that was independently received and verified on Windows. Physical phone-mode UI validation and the full matrix of window resizing, mouse and keyboard operation, monitor disconnection during editing and transfer, and recovery after the app is stopped remain pending.
