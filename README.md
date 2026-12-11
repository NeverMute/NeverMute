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
