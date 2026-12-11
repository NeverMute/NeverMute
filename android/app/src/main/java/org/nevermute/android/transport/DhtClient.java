package org.nevermute.android.transport;

import com.google.gson.*;
import org.nevermute.core.Protocol;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** BEP 44 client that can retrieve a salted mutable item by raw target alone. */
public final class DhtClient {
    private static final String[] BOOTSTRAP = {"router.bittorrent.com", "router.utorrent.com", "dht.transmissionbt.com"};
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] nodeId = new byte[20];
    private final List<InetSocketAddress> bootstrapOverride;
    private volatile boolean cancelled;
    private volatile DatagramSocket activeSocket;
    public DhtClient() { this(null); }
    DhtClient(List<InetSocketAddress> bootstrap) { bootstrapOverride = bootstrap; RANDOM.nextBytes(nodeId); }
    public void cancel() { cancelled = true; DatagramSocket s = activeSocket; if (s != null) s.close(); }

    /** Returns null only when reachable DHT nodes returned no verified item. */
    public synchronized JsonObject lookup(String targetHex) throws Exception {
        byte[] target = requireHex(targetHex, 20);
        try (DatagramSocket socket = open()) {
            Walk walk = walk(socket, target, true);
            if (walk.item != null) return walk.item;
            if (walk.replies == 0) throw new IOException("No DHT nodes responded. Check connectivity and try again.");
            return null;
        } finally { activeSocket = null; }
    }

    /** Publishes an already signed record, returning actual successful put acknowledgements. */
    public synchronized int put(JsonObject record) throws Exception {
        byte[] k = requireHex(record.get("k").getAsString(), 32);
        byte[] salt = requireHex(record.get("salt").getAsString(), 32);
        String targetHex = Protocol.hex(sha1(concat(k, salt)));
        validate(record, targetHex);
        try (DatagramSocket socket = open()) {
            byte[] target = Protocol.unhex(targetHex);
            Walk walk = walk(socket, target, false);
            walk.tokens.sort(Comparator.comparing(n -> distance(n.id, target)));
            int accepted = 0, attempts = 0;
            for (Node node : walk.tokens) {
                if (attempts++ >= 12) break;
                Map<String,Object> args = new TreeMap<>();
                args.put("id", nodeId);
                args.put("token", node.token);
                args.put("k", k);
                args.put("salt", salt);
                args.put("seq", record.get("seq").getAsLong());
                args.put("sig", requireHex(record.get("sig").getAsString(), 64));
                args.put("v", fromJson(record.get("v")));
                try {
                    Map<String,Object> answer = query(socket, node.address, "put", args);
                    if (answer.containsKey("r")) accepted++;
                } catch (IOException ignored) { checkCancelled(); }
            }
            return accepted;
        } finally { activeSocket = null; }
    }

    /** Performs full BEP 44 + NeverMute envelope validation; no secret is needed. */
    public static void validate(JsonObject record, String requestedTarget) throws Exception {
        byte[] k = requireHex(record.get("k").getAsString(), 32);
        byte[] salt = requireHex(record.get("salt").getAsString(), 32);
        byte[] sig = requireHex(record.get("sig").getAsString(), 64);
        if (record.get("seq").getAsLong() != 1) throw new IOException("Conflicting or unsupported pointer version");
        JsonObject v = record.getAsJsonObject("v");
        if (v == null || !"NeverMute/lookup/v1".equals(v.get("protocol").getAsString())) throw new IOException("Unknown DHT pointer format");
        for (Map.Entry<String,JsonElement> entry : v.entrySet()) if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) throw new IOException("Pointer fields must be byte strings");
        String target = Protocol.hex(sha1(concat(k, salt)));
        if (!target.equals(requestedTarget.toLowerCase(Locale.ROOT)) || !target.equals(v.get("search_key").getAsString())) throw new IOException("DHT pointer target mismatch");
        if (!Protocol.hex(salt).equals(v.get("lookup_salt").getAsString())) throw new IOException("DHT pointer salt mismatch");
        if (!Protocol.sha256(k).equals(v.get("author_id").getAsString())) throw new IOException("DHT pointer author mismatch");
        requireHex(v.get("network_id").getAsString(), 32);
        requireHex(v.get("infohash").getAsString(), 32);
        if (!"bittorrent-v2".equals(v.get("torrent_type").getAsString())) throw new IOException("Unsupported torrent type");
        String index = v.get("post_index").getAsString();
        if (!index.matches("0|[1-9][0-9]{0,19}") || new BigInteger(index).compareTo(new BigInteger("18446744073709551614")) > 0) throw new IOException("Invalid pointer post index");
        byte[] payload = Protocol.bencode(v);
        if (payload.length > 1000) throw new IOException("DHT pointer exceeds BEP 44 payload limit");
        byte[] message = concat("4:salt32:".getBytes(StandardCharsets.US_ASCII), salt,
                "3:seqi1e1:v".getBytes(StandardCharsets.US_ASCII), payload);
        if (!Protocol.verify(k, message, sig)) throw new IOException("Invalid DHT pointer signature");
    }

    private DatagramSocket open() throws SocketException {
        cancelled = false;
        DatagramSocket socket = new DatagramSocket();
        socket.setSoTimeout(1000);
        activeSocket = socket;
        return socket;
    }

    private Walk walk(DatagramSocket socket, byte[] target, boolean stopAtItem) throws Exception {
        Walk result = new Walk();
        List<Node> pending = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (bootstrapOverride != null) pending.addAll(bootstrapOverride.stream().map(a -> new Node(a, null)).collect(java.util.stream.Collectors.toList()));
        else for (String host : BOOTSTRAP) {
            try { pending.add(new Node(new InetSocketAddress(InetAddress.getByName(host), 6881), null)); }
            catch (UnknownHostException ignored) { }
        }
        long deadline = System.currentTimeMillis() + 45_000;
        for (int count = 0; count < 48 && !pending.isEmpty() && System.currentTimeMillis() < deadline; count++) {
            checkCancelled();
            pending.sort(Comparator.comparing(n -> distance(n.id, target)));
            Node next = pending.remove(0);
            if (!seen.add(next.address.toString())) { count--; continue; }
            Map<String,Object> args = new TreeMap<>();
            args.put("id", nodeId);
            args.put("target", target);
            try {
                Map<String,Object> envelope = query(socket, next.address, "get", args);
                Map<String,Object> r = asMap(envelope.get("r"));
                if (r == null) r = asMap(query(socket, next.address, "find_node", args).get("r"));
                if (r == null) continue;
                result.replies++;
                byte[] id = asBytes(r.get("id"));
                if (id != null && id.length == 20) next.id = id;
                byte[] token = asBytes(r.get("token"));
                if (token != null && token.length <= 128) { next.token = token; result.tokens.add(next); }
                addNodes(pending, seen, asBytes(r.get("nodes")), false);
                addNodes(pending, seen, asBytes(r.get("nodes6")), true);
                if (r.containsKey("k") && r.containsKey("sig") && r.containsKey("v")) {
                    try {
                        JsonObject record = new JsonObject();
                        record.addProperty("k", Protocol.hex(asBytes(r.get("k"))));
                        record.addProperty("sig", Protocol.hex(asBytes(r.get("sig"))));
                        record.addProperty("seq", ((Number)r.get("seq")).longValue());
                        JsonObject value = toJson(r.get("v")).getAsJsonObject();
                        record.add("v", value);
                        record.addProperty("salt", value.get("lookup_salt").getAsString());
                        validate(record, Protocol.hex(target));
                        result.item = record;
                        if (stopAtItem) return result;
                    } catch (Exception invalid) { /* an untrusted node cannot make a bad record valid */ }
                }
            } catch (IOException ignored) { checkCancelled(); }
        }
        return result;
    }

    private Map<String,Object> query(DatagramSocket socket, InetSocketAddress node, String method,
                                     Map<String,Object> args) throws IOException {
        checkCancelled();
        byte[] tx = new byte[4]; RANDOM.nextBytes(tx);
        Map<String,Object> message = new TreeMap<>();
        message.put("a", args); message.put("q", method); message.put("t", tx); message.put("y", "q");
        byte[] packet = encode(message);
        socket.send(new DatagramPacket(packet, packet.length, node));
        long deadline = System.currentTimeMillis() + 1000;
        byte[] buffer = new byte[65507];
        while (System.currentTimeMillis() < deadline) {
            checkCancelled();
            socket.setSoTimeout((int)Math.max(1, deadline - System.currentTimeMillis()));
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            socket.receive(reply);
            if (!reply.getAddress().equals(node.getAddress()) || reply.getPort() != node.getPort()) continue;
            Object decoded;
            try { decoded = new Decoder(Arrays.copyOf(buffer, reply.getLength())).read(0); }
            catch (RuntimeException malformed) { continue; }
            Map<String,Object> response = asMap(decoded);
            if (response == null || !Arrays.equals(tx, asBytes(response.get("t")))) continue;
            return response;
        }
        throw new SocketTimeoutException("DHT query timed out");
    }

    private void checkCancelled() throws InterruptedIOException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("DHT operation cancelled");
    }
    private static void addNodes(List<Node> pending, Set<String> seen, byte[] compact, boolean ipv6) throws IOException {
        if (compact == null) return;
        int ipBytes = ipv6 ? 16 : 4, size = 20 + ipBytes + 2;
        if (compact.length % size != 0) return;
        for (int offset = 0; offset < compact.length && pending.size() < 256; offset += size) {
            byte[] id = Arrays.copyOfRange(compact, offset, offset + 20);
            InetAddress ip = InetAddress.getByAddress(Arrays.copyOfRange(compact, offset + 20, offset + 20 + ipBytes));
            int port = ((compact[offset + size - 2] & 255) << 8) | (compact[offset + size - 1] & 255);
            if (port == 0 || ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isMulticastAddress()) continue;
            InetSocketAddress address = new InetSocketAddress(ip, port);
            if (!seen.contains(address.toString())) pending.add(new Node(address, id));
        }
    }
    private static BigInteger distance(byte[] id, byte[] target) {
        if (id == null || id.length != 20) return BigInteger.ONE.shiftLeft(160);
        byte[] xor = new byte[20]; for(int i=0;i<20;i++) xor[i]=(byte)(id[i]^target[i]);
        return new BigInteger(1,xor);
    }
    private static byte[] requireHex(String text,int length) throws IOException {
        if (text == null || !text.matches("[0-9a-f]{"+(length*2)+"}")) throw new IOException("Invalid hexadecimal DHT value");
        return Protocol.unhex(text);
    }
    private static byte[] sha1(byte[] value) throws Exception { return MessageDigest.getInstance("SHA-1").digest(value); }
    private static byte[] concat(byte[]... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for(byte[] value:values) out.write(value,0,value.length);
        return out.toByteArray();
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> asMap(Object value) { return value instanceof Map ? (Map<String,Object>)value:null; }
    private static byte[] asBytes(Object value) { return value instanceof byte[] ? (byte[])value:null; }
    private static Object fromJson(JsonElement element) {
        if(element.isJsonObject()) { Map<String,Object> out=new TreeMap<>(); for(Map.Entry<String,JsonElement> e:element.getAsJsonObject().entrySet())out.put(e.getKey(),fromJson(e.getValue())); return out; }
        if(element.isJsonArray()) { List<Object> out=new ArrayList<>();for(JsonElement e:element.getAsJsonArray())out.add(fromJson(e));return out; }
        JsonPrimitive p=element.getAsJsonPrimitive();return p.isNumber()?p.getAsLong():p.getAsString();
    }
    private static JsonElement toJson(Object value) {
        if(value instanceof Map) { JsonObject out=new JsonObject();for(Map.Entry<String,Object>e:asMap(value).entrySet())out.add(e.getKey(),toJson(e.getValue()));return out; }
        if(value instanceof List) { JsonArray out=new JsonArray();for(Object e:(List<?>)value)out.add(toJson(e));return out; }
        if(value instanceof Number)return new JsonPrimitive((Number)value);
        if(value instanceof byte[])return new JsonPrimitive(new String((byte[])value,StandardCharsets.UTF_8));
        throw new IllegalArgumentException("Unsupported bencoded value");
    }
    private static byte[] encode(Object value) throws IOException { ByteArrayOutputStream out=new ByteArrayOutputStream();write(out,value);return out.toByteArray(); }
    private static void write(OutputStream out,Object value) throws IOException {
        if(value instanceof Map) { out.write('d');for(Map.Entry<String,Object>e:new TreeMap<>(asMap(value)).entrySet()){write(out,e.getKey());write(out,e.getValue());}out.write('e'); }
        else if(value instanceof List) { out.write('l');for(Object e:(List<?>)value)write(out,e);out.write('e'); }
        else if(value instanceof Number)out.write(("i"+value+"e").getBytes(StandardCharsets.US_ASCII));
        else { byte[] bytes=value instanceof byte[]?(byte[])value:String.valueOf(value).getBytes(StandardCharsets.UTF_8);out.write((bytes.length+":").getBytes(StandardCharsets.US_ASCII));out.write(bytes); }
    }
    private static final class Node { final InetSocketAddress address;byte[] id,token;Node(InetSocketAddress a,byte[]i){address=a;id=i;} }
    private static final class Walk { JsonObject item;int replies;final List<Node>tokens=new ArrayList<>(); }
    private static final class Decoder {
        final byte[] data;int pos,items;
        Decoder(byte[]data){this.data=data;}
        Object read(int depth) {
            if(depth>12||pos>=data.length||items++>4096)throw new IllegalArgumentException("Invalid DHT bencoding");
            int c=data[pos]&255;
            if(c=='d'){pos++;Map<String,Object>m=new TreeMap<>();while(peek()!='e'){String key=new String((byte[])read(depth+1),StandardCharsets.US_ASCII);if(m.containsKey(key))throw new IllegalArgumentException("Duplicate key");m.put(key,read(depth+1));}pos++;return m;}
            if(c=='l'){pos++;List<Object>l=new ArrayList<>();while(peek()!='e')l.add(read(depth+1));pos++;return l;}
            if(c=='i'){pos++;int begin=pos;while(peek()!='e')pos++;String integer=new String(data,begin,pos-begin,StandardCharsets.US_ASCII);pos++;if(!integer.matches("0|-?[1-9][0-9]*"))throw new IllegalArgumentException("Bad integer");return Long.parseLong(integer);}
            int begin=pos;while(peek()!=':') {if(peek()<'0'||peek()>'9'||pos-begin>6)throw new IllegalArgumentException("Bad length");pos++;}int len=Integer.parseInt(new String(data,begin,pos-begin,StandardCharsets.US_ASCII));pos++;if(len<0||len>data.length-pos)throw new IllegalArgumentException("Truncated value");byte[]result=Arrays.copyOfRange(data,pos,pos+len);pos+=len;return result;
        }
        int peek(){if(pos>=data.length)throw new IllegalArgumentException("Truncated DHT packet");return data[pos]&255;}
    }
}
