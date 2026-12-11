package org.nevermute.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.nevermute.core.Protocol;
import org.nevermute.android.transport.DhtClient;
import java.lang.reflect.*;
import java.math.BigInteger;
import java.net.*;
import java.util.*;

/** Read-only public BEP 5 get_peers walk, independent of the native BitTorrent session. */
public final class PeerDiscoveryProbe {
    private static final String[] BOOTSTRAP={"router.bittorrent.com","router.utorrent.com","dht.transmissionbt.com"};
    private static final class Node {
        final InetSocketAddress address; final byte[] id;
        Node(InetSocketAddress address,byte[] id){this.address=address;this.id=id;}
    }
    @SuppressWarnings("unchecked")
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("[0-9a-fA-F]{64}"))throw new IllegalArgumentException("Usage: PeerDiscoveryProbe <full-v2-infohash-hex>");
        String fullHash=args[0].toLowerCase(Locale.ROOT),key=fullHash.substring(0,40);byte[]target=Protocol.unhex(key);
        JsonObject receipt=new JsonObject();receipt.addProperty("probe","public-bep5-v2-get-peers");receipt.addProperty("infohash",fullHash);receipt.addProperty("dht_key",key);
        long started=System.currentTimeMillis();int queried=0,replies=0,errors=0;
        List<Node>pending=new ArrayList<>();Set<String>queued=new HashSet<>();
        Map<String,Set<String>>peers=new TreeMap<>();JsonArray replySources=new JsonArray();
        DhtClient client=new DhtClient();
        Method open=DhtClient.class.getDeclaredMethod("open");open.setAccessible(true);
        Method query=DhtClient.class.getDeclaredMethod("query",DatagramSocket.class,InetSocketAddress.class,String.class,Map.class);query.setAccessible(true);
        Field idField=DhtClient.class.getDeclaredField("nodeId");idField.setAccessible(true);byte[]nodeId=(byte[])idField.get(client);
        try(DatagramSocket socket=(DatagramSocket)open.invoke(client)) {
            for(String host:BOOTSTRAP)try{InetSocketAddress address=new InetSocketAddress(InetAddress.getByName(host),6881);if(queued.add(endpoint(address)))pending.add(new Node(address,null));}catch(UnknownHostException ignored){}
            long deadline=System.currentTimeMillis()+60000;
            while(!pending.isEmpty()&&queried<48&&System.currentTimeMillis()<deadline){
                pending.sort(Comparator.comparing(n->distance(n.id,target)));Node node=pending.remove(0);queried++;
                Map<String,Object>request=new TreeMap<>();request.put("id",nodeId);request.put("info_hash",target);
                try {
                    Map<String,Object>envelope=(Map<String,Object>)query.invoke(client,socket,node.address,"get_peers",request);
                    Object r=envelope.get("r");if(!(r instanceof Map)){errors++;continue;}Map<String,Object>reply=(Map<String,Object>)r;replies++;
                    String source=endpoint(node.address);replySources.add(source);
                    Object values=reply.get("values");
                    if(values instanceof List)for(Object item:(List<?>)values){
                        if(!(item instanceof byte[]))continue;byte[]compact=(byte[])item;if(compact.length!=6&&compact.length!=18)continue;
                        int ipBytes=compact.length-2,port=((compact[ipBytes]&255)<<8)|(compact[ipBytes+1]&255);
                        InetAddress address=InetAddress.getByAddress(Arrays.copyOfRange(compact,0,ipBytes));
                        if(port==0||address.isAnyLocalAddress()||address.isMulticastAddress())continue;
                        String peer=endpoint(new InetSocketAddress(address,port));peers.computeIfAbsent(peer,k->new TreeSet<>()).add(source);
                    }
                    addNodes(pending,queued,reply.get("nodes"),false);addNodes(pending,queued,reply.get("nodes6"),true);
                } catch(InvocationTargetException failed){errors++;}
                catch(SocketException malformed){errors++;}
                if(queried%10==0)System.err.println("get_peers queried="+queried+" replies="+replies+" discovered_peer_endpoints="+peers.size());
            }
        } catch(Exception failure){receipt.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());}
        finally{client.cancel();}
        JsonArray found=new JsonArray();
        for(Map.Entry<String,Set<String>>entry:peers.entrySet()){
            JsonObject peer=new JsonObject();peer.addProperty("endpoint",entry.getKey());JsonArray sources=new JsonArray();for(String source:entry.getValue())sources.add(source);peer.add("sources",sources);found.add(peer);
        }
        receipt.addProperty("queried_nodes",queried);receipt.addProperty("reply_nodes",replies);receipt.addProperty("query_errors",errors);
        receipt.addProperty("peer_count",peers.size());receipt.add("peers",found);receipt.add("reply_sources",replySources);
        receipt.addProperty("status",!peers.isEmpty()?"peer-endpoints-returned":replies>0?"reachable-nodes-returned-no-peer-endpoints":"no-replies");
        receipt.addProperty("elapsed_ms",System.currentTimeMillis()-started);receipt.addProperty("peer_connections_attempted",false);
        System.out.println(Protocol.canonical(receipt));
    }
    private static String endpoint(InetSocketAddress address){String ip=address.getAddress().getHostAddress();return(ip.contains(":")?"["+ip+"]":ip)+":"+address.getPort();}
    private static BigInteger distance(byte[]id,byte[]target){if(id==null||id.length!=20)return BigInteger.ONE.shiftLeft(160);byte[]xor=new byte[20];for(int i=0;i<20;i++)xor[i]=(byte)(id[i]^target[i]);return new BigInteger(1,xor);}
    private static void addNodes(List<Node>pending,Set<String>queued,Object value,boolean ipv6)throws Exception{
        if(!(value instanceof byte[]))return;byte[]data=(byte[])value;int ipBytes=ipv6?16:4,width=20+ipBytes+2;
        if(data.length%width!=0)return;
        for(int offset=0;offset<data.length&&pending.size()<256;offset+=width){
            byte[]id=Arrays.copyOfRange(data,offset,offset+20);InetAddress ip=InetAddress.getByAddress(Arrays.copyOfRange(data,offset+20,offset+20+ipBytes));
            int port=((data[offset+width-2]&255)<<8)|(data[offset+width-1]&255);
            if(port==0||ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||ip.isSiteLocalAddress()||ip.isMulticastAddress())continue;
            InetSocketAddress address=new InetSocketAddress(ip,port);if(queued.add(endpoint(address)))pending.add(new Node(address,id));
        }
    }
}
