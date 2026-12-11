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

An author creates a cryptographic key pair. The public key is intended for distribution, while the private key remains with the author.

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

SearchKey(i) = PRF(
    ChannelSecret,
    Encode("NeverMute/search/v1", NetworkID, AuthorID, i)
)
```

`PasswordKDF` derives a secret from the password. `PRF` is a deterministic cryptographic function keyed by a secret: the same inputs always produce the same output. `Encode` specifies an unambiguous representation of all components, including the post index.

Proposed choices are **Argon2id** for password-based secret derivation and **HMAC-SHA-256** for computing search keys. This construction requires no additional random number generator after hashing. The algorithms and their parameters must be fixed in the protocol specification. See [Argon2 — RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html) and [HMAC — RFC 2104](https://www.rfc-editor.org/rfc/rfc2104.html).

The salt may be public. To recover the sequence from the password, the salt must be preserved together with the `PasswordKDF` parameters. `ChannelSecret` is never published.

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

The author can announce `SearchKey(1)` before writing the next post: the search key depends on the channel secret and post index.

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

The client checks that the post conforms to the network configuration, that the public key's hash matches `AuthorID`, and that the signature is valid. **Ed25519** is a proposed signature algorithm. See [RFC 8032](https://www.rfc-editor.org/rfc/rfc8032.html).

To allow readers to start from any post, the proposed format includes the author's public key in every publication. This lets the client verify a post immediately, without first locating the root post.

### 7. Connecting logical names to torrents

The implementation needs a separate discovery mechanism. Standard BitTorrent DHT finds peers using a known `infohash`; a file or folder name alone does not provide this lookup. See [BEP 5](https://www.bittorrent.org/beps/bep_0005.html).

The architecture therefore needs the following sequence:

```text
NetworkID.AuthorID.SearchKey(i)
                ↓
Decentralized resolution of the logical name to a torrent
                ↓
             infohash
                ↓
       Download via BitTorrent
```

The search name of a future post is known in advance. Its mapping to a specific torrent is established when the post is published. The design of this discovery mechanism is the next part of the architecture to be defined.
