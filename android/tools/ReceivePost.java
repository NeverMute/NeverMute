package org.nevermute.tools;

import com.google.gson.*;
import com.frostwire.jlibtorrent.*;
import com.frostwire.jlibtorrent.alerts.*;
import com.frostwire.jlibtorrent.swig.settings_pack;
import org.nevermute.core.Protocol;
import org.nevermute.android.transport.DhtClient;
import org.nevermute.android.transport.TorrentEngine;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;

/** Desktop receiver using the same validated protocol and transport as the Android client. */
public final class ReceivePost {
    public static void main(String[] args) throws Exception {
        if(args.length<4)throw new IllegalArgumentException("Usage: ReceivePost NetworkID AuthorID SearchKey OutputDirectory [maxBytes] [listenPort] [listenAddress] [outgoingInterface-or-dash] [host:port ...]");
        String network=args[0],author=args[1],search=args[2];
        requireHex(network,64);requireHex(author,64);requireHex(search,40);
        File output=new File(args[3]).getCanonicalFile();
        if(!output.isDirectory()&&!output.mkdirs())throw new IOException("Cannot create output directory");
        long budget=args.length>=5?Long.parseLong(args[4]):268435456L;
        int listenPort=args.length>=6?Integer.parseInt(args[5]):48081;
        String listenAddress=args.length>=7?args[6]:"0.0.0.0";
        String outgoingInterface=args.length>=8&&!"-".equals(args[7])?args[7]:"";
        if(budget<=0)throw new IllegalArgumentException("Budget must be positive");
        if(listenPort<1024||listenPort>65535)throw new IllegalArgumentException("Listen port must be 1024..65535");
        JsonObject receipt=new JsonObject();
        receipt.addProperty("operation","receive-real-post");receipt.addProperty("started_utc",Instant.now().toString());
        receipt.addProperty("network_id",network);receipt.addProperty("author_id",author);receipt.addProperty("search_key",search);
        receipt.addProperty("max_bytes",budget);receipt.addProperty("pointer_verified",false);receipt.addProperty("payload_verified",false);
        receipt.addProperty("root_anchor_verified",false);
        receipt.addProperty("configured_listen_port",listenPort);
        receipt.addProperty("configured_listen_address",listenAddress);
        receipt.addProperty("configured_outgoing_interface",outgoingInterface);
        long started=System.currentTimeMillis();
        DhtClient dht=new DhtClient();TorrentEngine engine=null;String infohash=null;int result=2;
        try {
            receipt.addProperty("status","looking-up-public-dht");checkpoint(output,receipt);
            JsonObject pointer=dht.lookup(search);
            if(pointer==null)throw new IOException("Reachable DHT nodes returned no verified record at the requested target");
            DhtClient.validate(pointer,search);
            JsonObject value=pointer.getAsJsonObject("v");
            match(value,"network_id",network);match(value,"author_id",author);match(value,"search_key",search);
            infohash=value.get("infohash").getAsString();
            Files.write(new File(output,"public-pointer.json").toPath(),Protocol.canonicalBytes(pointer));
            receipt.addProperty("pointer_verified",true);receipt.addProperty("infohash",infohash);
            receipt.addProperty("index",value.get("post_index").getAsString());
            receipt.addProperty("status","signed-pointer-verified-fetching-publication");checkpoint(output,receipt);
            engine=desktopEngine(new File(output,"transport-state"),listenPort,listenAddress,outgoingInterface);
            for(int i=8;i<args.length;i++) {
                int colon=args[i].lastIndexOf(':');
                if(colon<=0)throw new IllegalArgumentException("Peer hint must be host:port");
                engine.addDirectPeer(args[i].substring(0,colon),Integer.parseInt(args[i].substring(colon+1)));
            }
            final TorrentEngine activeEngine=engine;final String activeHash=infohash;
            File packageRoot=null;
            for(int attempt=1;attempt<=2;attempt++) {
                receipt.addProperty("transfer_attempts",attempt);
                try {
                    packageRoot=engine.fetch(infohash,new File(output,"payload"),null,budget,message->{
                        System.err.println("PROGRESS "+message+" "+Protocol.canonical(diagnostics(activeEngine,activeHash)));
                    });
                    break;
                } catch(IOException failure) {
                    if(attempt==2||!String.valueOf(failure.getMessage()).contains("Torrent metadata was not found"))throw failure;
                    System.err.println("RETRY Same infohash after the native DHT has warmed up: "+Protocol.canonical(diagnostics(engine,infohash)));
                }
            }
            JsonObject verified=Protocol.verifyPackage(packageRoot,true);
            match(verified,"network_id",network);match(verified,"author_id",author);match(verified,"search_key",search);
            match(verified,"public_key",pointer.get("k").getAsString());
            match(verified,"lookup_salt",value.get("lookup_salt").getAsString());
            match(verified,"index",value.get("post_index").getAsString());
            receipt.addProperty("payload_verified",true);receipt.addProperty("status","verified-publication-downloaded");
            receipt.addProperty("package_path",packageRoot.getCanonicalPath());
            receipt.addProperty("title",verified.get("title").getAsString());
            receipt.addProperty("verification",verified.get("verification").getAsString());
            receipt.addProperty("file_count",countFiles(packageRoot));receipt.addProperty("total_file_bytes",countBytes(packageRoot));
            receipt.addProperty("root_anchor_verified","0".equals(verified.get("index").getAsString()));
            receipt.addProperty("root_anchor_status","0".equals(verified.get("index").getAsString())?"requested-post-is-verified-root":"root-not-fetched-for-this-nonroot-post");
            Files.write(new File(output,"verified-post-summary.json").toPath(),Protocol.canonicalBytes(verified));
            result=0;
        } catch(Exception|LinkageError failure) {
            receipt.addProperty("status",receipt.get("pointer_verified").getAsBoolean()?"pointer-verified-publication-not-downloaded":"lookup-or-pointer-validation-failed");
            receipt.addProperty("error",failure.getClass().getSimpleName()+": "+String.valueOf(failure.getMessage()));
        } finally {
            if(engine!=null){receipt.add("transport",diagnostics(engine,infohash));engine.stop();}
            dht.cancel();receipt.addProperty("elapsed_ms",System.currentTimeMillis()-started);
            receipt.addProperty("finished_utc",Instant.now().toString());checkpoint(output,receipt);
        }
        if(result!=0)System.exit(result);
    }
    private static void checkpoint(File output,JsonObject receipt)throws IOException{
        Files.write(new File(output,"receive-receipt.json").toPath(),Protocol.canonicalBytes(receipt));
        System.out.println(Protocol.canonical(receipt));System.out.flush();
    }
    private static void requireHex(String text,int characters){if(!text.matches("[0-9a-f]{"+characters+"}"))throw new IllegalArgumentException("Expected lowercase hexadecimal identifier of length "+characters);}
    private static TorrentEngine desktopEngine(File stateDir,int port,String listenAddress,String outgoingInterface)throws Exception{
        if(!stateDir.isDirectory()&&!stateDir.mkdirs())throw new IOException("Cannot create native transport state directory");
        SettingsPack settings=new SettingsPack();settings.setEnableDht(true);settings.setEnableLsd(true);
        settings.setMaxMetadataSize(2*1024*1024);
        settings.setDhtBootstrapNodes("router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881");
        settings.setInteger(settings_pack.int_types.alert_mask.swigValue(),
                Alert.ERROR_NOTIFICATION.or_(Alert.PEER_NOTIFICATION).or_(Alert.CONNECT_NOTIFICATION)
                        .or_(Alert.DHT_NOTIFICATION).or_(Alert.DHT_OPERATION_NOTIFICATION).or_(Alert.STATUS_NOTIFICATION).to_int());
        settings.listenInterfaces(listenAddress+":"+port).connectionsLimit(80).activeDownloads(3).activeSeeds(20).userAgent("NeverMute desktop receive/0.1");
        if(!outgoingInterface.isEmpty())settings.setString(settings_pack.string_types.outgoing_interfaces.swigValue(),outgoingInterface);
        SessionManager manager=new SessionManager();
        File eventLog=new File(stateDir.getParentFile(),"native-events.jsonl");
        manager.addListener(new AlertListener(){
            private int outgoing;
            public int[] types(){return null;}
            public void alert(Alert<?> alert){
                JsonObject event=new JsonObject();
                if(alert instanceof PeerErrorAlert){PeerErrorAlert a=(PeerErrorAlert)alert;event.addProperty("event","peer-error");event.addProperty("endpoint",String.valueOf(a.endpoint()));event.addProperty("operation",String.valueOf(a.operation()));event.addProperty("error",a.error().message());event.addProperty("error_code",a.error().value());}
                else if(alert instanceof PeerDisconnectedAlert){PeerDisconnectedAlert a=(PeerDisconnectedAlert)alert;event.addProperty("event","peer-disconnected");event.addProperty("endpoint",String.valueOf(a.endpoint()));event.addProperty("operation",String.valueOf(a.operation()));event.addProperty("error",a.error().message());event.addProperty("reason",String.valueOf(a.reason()));}
                else if(alert instanceof PeerConnectAlert){PeerConnectAlert a=(PeerConnectAlert)alert;event.addProperty("event","peer-connect-start");event.addProperty("endpoint",String.valueOf(a.endpoint()));event.addProperty("socket_type",a.socketType());}
                else if(alert instanceof DhtGetPeersReplyAlert){DhtGetPeersReplyAlert a=(DhtGetPeersReplyAlert)alert;event.addProperty("event","dht-get-peers-reply");event.addProperty("dht_key",String.valueOf(a.infoHash()));event.addProperty("peer_count",a.numPeers());JsonArray peers=new JsonArray();for(TcpEndpoint peer:a.peers())peers.add(String.valueOf(peer));event.add("peers",peers);}
                else if(alert instanceof DhtOutgoingGetPeersAlert){if(outgoing++>=5)return;DhtOutgoingGetPeersAlert a=(DhtOutgoingGetPeersAlert)alert;event.addProperty("event","dht-get-peers-query");event.addProperty("dht_key",String.valueOf(a.infoHash()));event.addProperty("node",String.valueOf(a.endpoint()));}
                else if(alert.type()==AlertType.METADATA_RECEIVED){event.addProperty("event","metadata-received");event.addProperty("message",alert.message());}
                else return;
                event.addProperty("utc",Instant.now().toString());String json=Protocol.canonical(event);
                System.err.println("NATIVE "+json);
                try{Files.write(eventLog.toPath(),(json+"\n").getBytes(StandardCharsets.UTF_8),java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);}catch(IOException ignored){}
            }
        });
        manager.start(new SessionParams(settings));
        TorrentEngine engine=new TorrentEngine(stateDir);
        Field field=TorrentEngine.class.getDeclaredField("session");field.setAccessible(true);field.set(engine,manager);
        Thread warmLookup=new Thread(()->{
            long last=0;
            while(manager.isRunning()){
                try{
                    manager.postDhtStats();
                    if(manager.dhtNodes()>0&&System.currentTimeMillis()-last>=10_000){
                        for(TorrentHandle handle:manager.getTorrentHandles())if(handle!=null&&handle.isValid()&&!handle.status().hasMetadata())handle.forceDHTAnnounce();
                        last=System.currentTimeMillis();
                    }
                    Thread.sleep(1000);
                }catch(Exception failure){if(!manager.isRunning())break;}
            }
        },"desktop-warm-dht-lookup");warmLookup.setDaemon(true);warmLookup.start();
        return engine;
    }
    private static void match(JsonObject object,String key,String expected)throws IOException{if(!object.has(key)||!expected.equals(object.get(key).getAsString()))throw new IOException("Requested publication mismatch: "+key);}
    private static JsonObject diagnostics(TorrentEngine engine,String hash){
        JsonObject out=new JsonObject();
        try{
            Field field=TorrentEngine.class.getDeclaredField("session");field.setAccessible(true);
            SessionManager session=(SessionManager)field.get(engine);
            if(session==null){out.addProperty("session_running",false);return out;}
            out.addProperty("session_running",session.isRunning());out.addProperty("dht_nodes",session.dhtNodes());
            out.addProperty("listen_port",session.listenPort());out.addProperty("dht_running",session.isDhtRunning());
            JsonArray listenEndpoints=new JsonArray();for(String endpoint:session.listenEndpoints())listenEndpoints.add(endpoint);out.add("listen_endpoints",listenEndpoints);
            if(hash!=null){TorrentHandle handle=session.find(new Sha256Hash(hash));if(handle!=null&&handle.isValid()){
                TorrentStatus status=handle.status();out.addProperty("peers",status.numPeers());out.addProperty("seeds",status.numSeeds());
                out.addProperty("peer_candidates",status.connectCandidates());out.addProperty("metadata_available",status.hasMetadata());
                out.addProperty("state",String.valueOf(status.state()));out.addProperty("downloaded_bytes",status.totalPayloadDownload());
                if(status.errorCode().isError())out.addProperty("torrent_error",status.errorCode().message());
            }}
        }catch(Exception|LinkageError failure){out.addProperty("diagnostic_error",failure.getClass().getSimpleName()+": "+failure.getMessage());}
        return out;
    }
    private static long countFiles(File file){if(!file.isDirectory())return 1;long n=0;File[]children=file.listFiles();if(children!=null)for(File child:children)n+=countFiles(child);return n;}
    private static long countBytes(File file){if(!file.isDirectory())return file.length();long n=0;File[]children=file.listFiles();if(children!=null)for(File child:children)n+=countBytes(child);return n;}
}
