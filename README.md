# NeverMute

NeverMute is a project for a decentralized social network with the freedom to publish and choose information sources built into its architecture. Its goal is to eliminate centralized control over content storage and readers' access to posts from the authors they choose to follow.

NeverMute is built around a P2P torrent network for storing and distributing content. Posts are stored by network participants, removing dependence on a single server and its owner.

Distributed storage alone, however, is not enough. Content can remain available while disappearing from readers' view. An aggregator controls the news feed and can suppress a particular author's posts by excluding them from the feed or reducing their visibility. This is soft censorship: there is no formal ban, yet the connection between an author and their audience is controlled by an intermediary.

To address this problem, NeverMute uses the concept of **Reverse Blockchain**.

Each post contains its own search key and announces the search key for the next post. A reader who finds one post by an author can therefore find the next one and continue following the sequence without an aggregator's help.

A single discovered post thus becomes a starting point for following the author's future posts. An aggregator helps readers discover new sources, while continued access to a chosen source is provided by the structure of the posts themselves.

**Readers remain in control of which authors and sources they follow.**

The project is designed to include four components:

- **A desktop client** for running on a local computer.
- **An Android client** for running on a phone.
- **An aggregator server** that can be deployed to search for posts and build feeds.
- **Documentation** covering the architecture, operating principles, and deployment of the system.

## Reverse Blockchain

This section describes the proposed Reverse Blockchain design. Its central property is that **an author can compute the search key for any of their posts in advance, before knowing its content. A reader obtains the search key for the next post from the preceding one.**

### 1. Network configuration

NeverMute starts with an immutable network configuration file. It defines the structure of posts: required fields, supported formats, size limits for previews and other data, and validation rules.

The file contains no server list. It describes the rules of the network itself.

The hash of the exact bytes of this file becomes the network identifier and the first component of every post's name:

```text
NetworkID = Hash(network_config)
```

Changing the configuration produces a different network identifier. Published rules therefore cannot be silently replaced: clients will detect a hash mismatch.

### 2. Author identifier

For the BEP 44-based discovery design described below, an author creates an Ed25519 key pair. The public key is intended for distribution, while the private key remains with the author.

The hash of the public key, encoded in a specified format, becomes the second component of the name:

```text
AuthorID = Hash(author_public_key)
```

Together, `NetworkID` and `AuthorID` identify the network and author associated with a post.

### 3. Channel secret and search keys

A secret is created once for each channel. It allows the author to compute a post's search key from its index.

The design distinguishes two values:

- **Channel salt**: a random value generated when the channel is created.
- **Channel secret**: a value derived from the password and salt and kept private.

The general scheme is:

```text
ChannelSecret = PasswordKDF(channel_password, channel_salt)

LookupSalt(i) = PRF(
    ChannelSecret,
    Encode("NeverMute/discovery/v1", NetworkID, AuthorID, i)
)

SearchKey(i) = SHA1(
    author_public_key || LookupSalt(i)
)
```

`PasswordKDF` derives a secret from the password. `PRF` is a deterministic cryptographic function keyed by a secret: the same inputs always produce the same output. `Encode` specifies an unambiguous representation of all components, including the post index.

Proposed choices are **Argon2id** for password-based secret derivation and **HMAC-SHA-256** as the PRF for computing per-post lookup salts. This construction requires no additional random number generator after hashing. The password KDF, PRF, and their parameters must be fixed in the protocol specification. See [Argon2 — RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html) and [HMAC — RFC 2104](https://www.rfc-editor.org/rfc/rfc2104.html).

`LookupSalt(i)` is 32 bytes and is distinct from the channel salt used by `PasswordKDF`. The Ed25519 public key is 32 bytes; hashing its raw bytes concatenated with the lookup salt produces a 20-byte `SearchKey(i)`, which is also the address of the corresponding BEP 44 record. The lookup salt becomes public when included in that record. See [BEP 44](https://www.bittorrent.org/beps/bep_0044.html).

The channel salt may be public. To recover the sequence from the password, the channel salt must be preserved together with the `PasswordKDF` parameters; the same public key and network context must also be used. `ChannelSecret` is never published.

The author can compute `SearchKey(0)`, `SearchKey(1)`, or `SearchKey(1000000)` directly, without computing all preceding keys in sequence.

### 4. Post names and the root post

The three components form a post's logical name:

```text
NetworkID.AuthorID.SearchKey(i)
```

This name can also be used for the folder containing the post's content.

The first publication is the **root post**, with index `0`. It must contain the author's public key. The author may also include a channel title, description, images, previews, and any other profile information they wish to make public.

The root post also contains its own search key and announces the key for the next post:

```text
Root post:
    index           = 0
    search_key      = SearchKey(0)
    next_search_key = SearchKey(1)
    public_key      = author's public key
    profile         = public channel information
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

The proposed design requires a digital signature on every post. The signature must cover the network identifier, post index, current and next search keys, content, and attachment hashes.

The client checks that the post conforms to the network configuration, that the public key's hash matches `AuthorID`, and that the signature is valid. This BEP 44-based design uses **Ed25519** for the author's key pair and signatures. See [RFC 8032](https://www.rfc-editor.org/rfc/rfc8032.html).

To allow readers to start from any post, the proposed format includes the author's public key in every publication. This lets the client verify a post immediately, without first locating the root post.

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
LookupSalt(i) = PRF(
    ChannelSecret,
    Encode("NeverMute/discovery/v1", NetworkID, AuthorID, i)
)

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
    post_index:   i,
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
2. The author creates and signs the post, including the announcement of `SearchKey(i + 1)`.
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

After downloading the post, the client separately verifies its signature, network identifier, search key, index, and compliance with the network configuration.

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
