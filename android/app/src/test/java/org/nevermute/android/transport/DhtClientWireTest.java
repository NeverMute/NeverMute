package org.nevermute.android.transport;

import com.google.gson.*;
import org.junit.Test;
import org.nevermute.core.Protocol;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class DhtClientWireTest {
    @Test public void loopbackRawTargetLookupAndAcknowledgedPut() throws Exception {
        JsonObject network=Protocol.defaultNetwork();
        JsonObject identity=Protocol.createIdentity(network,"DHT fixture","","password");
        JsonObject post=new JsonObject();for(String key:Arrays.asList("network_id","author_id","public_key"))post.add(key,identity.get(key));post.addProperty("index","0");post.addProperty("search_key",Protocol.searchKey(identity,0));post.addProperty("lookup_salt",Protocol.hex(Protocol.lookupSalt(identity,0)));
        JsonObject record=Protocol.signLookup(identity,post,"01".repeat(32));
        AtomicInteger puts=new AtomicInteger();
        try(DatagramSocket server=new DatagramSocket(new InetSocketAddress("127.0.0.1",0))) {
            Thread responder=new Thread(() -> {
                try {
                    while(!server.isClosed()) {
                        byte[] buffer=new byte[65507];DatagramPacket p=new DatagramPacket(buffer,buffer.length);server.receive(p);
                        Map<String,Object> request=map(new Parser(Arrays.copyOf(buffer,p.getLength())).read());
                        Map<String,Object> r=new TreeMap<>();r.put("id",new byte[20]);
                        String method=text(request.get("q"));
                        if(method.equals("get")) {
                            assertArrayEquals(Protocol.unhex(post.get("search_key").getAsString()),(byte[])map(request.get("a")).get("target"));
                            r.put("token","test-token");r.put("nodes",new byte[0]);
                            r.put("k",Protocol.unhex(record.get("k").getAsString()));r.put("sig",Protocol.unhex(record.get("sig").getAsString()));r.put("seq",1L);r.put("v",jsonValue(record.get("v")));
                        } else if(method.equals("put")) {
                            Map<String,Object> args=map(request.get("a"));
                            assertArrayEquals(Protocol.unhex(record.get("salt").getAsString()),(byte[])args.get("salt"));
                            assertArrayEquals(Protocol.unhex(record.get("sig").getAsString()),(byte[])args.get("sig"));
                            assertEquals(1L,args.get("seq"));puts.incrementAndGet();
                        }
                        Map<String,Object> reply=new TreeMap<>();reply.put("r",r);reply.put("t",request.get("t"));reply.put("y","r");byte[] bytes=encode(reply);server.send(new DatagramPacket(bytes,bytes.length,p.getSocketAddress()));
                    }
                }catch(Exception ignored) { }
            });responder.setDaemon(true);responder.start();
            DhtClient client=new DhtClient(Collections.singletonList(new InetSocketAddress("127.0.0.1",server.getLocalPort())));
            JsonObject found=client.lookup(post.get("search_key").getAsString());assertNotNull(found);assertEquals(record.getAsJsonObject("v"),found.getAsJsonObject("v"));
            assertEquals(1,client.put(record));assertEquals(1,puts.get());
            JsonObject tampered=record.deepCopy();tampered.getAsJsonObject("v").addProperty("infohash","02".repeat(32));
            try {DhtClient.validate(tampered,post.get("search_key").getAsString());fail("Tampered signature accepted");}catch(IOException expected) { }
        }
    }
    @SuppressWarnings("unchecked")static Map<String,Object>map(Object x){return(Map<String,Object>)x;}
    static String text(Object x){return new String((byte[])x,StandardCharsets.UTF_8);}
    static Object jsonValue(JsonElement e){if(e.isJsonObject()){Map<String,Object>m=new TreeMap<>();for(Map.Entry<String,JsonElement>x:e.getAsJsonObject().entrySet())m.put(x.getKey(),jsonValue(x.getValue()));return m;}return e.getAsString();}
    static byte[]encode(Object x)throws IOException{ByteArrayOutputStream o=new ByteArrayOutputStream();write(o,x);return o.toByteArray();}
    static void write(OutputStream o,Object x)throws IOException{if(x instanceof Map){o.write('d');for(Map.Entry<String,Object>e:map(x).entrySet()){write(o,e.getKey());write(o,e.getValue());}o.write('e');}else if(x instanceof Number)o.write(("i"+x+"e").getBytes(StandardCharsets.US_ASCII));else{byte[]b=x instanceof byte[]?(byte[])x:String.valueOf(x).getBytes(StandardCharsets.UTF_8);o.write((b.length+":").getBytes(StandardCharsets.US_ASCII));o.write(b);}}
    static final class Parser{byte[]b;int p;Parser(byte[]b){this.b=b;}Object read(){if(b[p]=='d'){p++;Map<String,Object>m=new TreeMap<>();while(b[p]!='e'){String k=text(read());m.put(k,read());}p++;return m;}if(b[p]=='i'){int s=++p;while(b[p]!='e')p++;return Long.parseLong(new String(b,s,p++-s,StandardCharsets.US_ASCII));}int s=p;while(b[p]!=':')p++;int n=Integer.parseInt(new String(b,s,p++-s,StandardCharsets.US_ASCII));byte[]r=Arrays.copyOfRange(b,p,p+n);p+=n;return r;}}
}
