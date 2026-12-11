package org.nevermute.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.util.Collections;

/** Small reproducible entry point for package smoke checks; never prints credentials. */
public final class ProtocolCli {
    private ProtocolCli() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[0].equals("fixture") || args[0].equals("verify"))) {
            throw new IllegalArgumentException("Usage: ProtocolCli fixture|verify <package-directory>");
        }
        File directory = new File(args[1]);
        JsonObject result;
        if (args[0].equals("fixture")) {
            JsonObject network = Protocol.defaultNetwork();
            JsonObject identity = Protocol.createIdentity(network, "NeverMute fixture", "Local protocol and torrent smoke check", "fixture-password-not-a-real-channel");
            result = Protocol.preparePackage(directory, network, identity, 0,
                    "NeverMute signed package fixture", "A local fixture for protocol validation.",
                    "This package exercises canonical JSON, Ed25519 signatures, package hashes and torrent transport.",
                    "# NeverMute\n\nThis is a generated validation fixture, not a live public channel.",
                    new JsonArray(), Collections.emptyList());
        } else {
            result = Protocol.verifyPackage(directory, true);
        }
        JsonObject receipt = new JsonObject();
        for (String field : new String[]{"network_id", "author_id", "search_key", "index", "title", "verification", "path"})
            receipt.add(field, result.get(field));
        System.out.println(Protocol.canonical(receipt));
    }
}
