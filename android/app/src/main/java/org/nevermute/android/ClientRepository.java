package org.nevermute.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.google.gson.*;
import org.nevermute.core.Protocol;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.zip.*;

/** Persistent user state is separate from disposable downloads and private identities. */
public final class ClientRepository {
    private static ClientRepository shared;
    public static synchronized ClientRepository open(Context context) throws Exception {
        if (shared == null) shared = new ClientRepository(context.getApplicationContext());
        return shared;
    }
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String KEY_ALIAS = "NeverMute.identity.v1";
    public final Context context;
    public final File rootDir, packagesDir, inboxDir;
    public final ExecutorService worker = Executors.newSingleThreadExecutor();
    public JsonObject state;
    private final File stateFile;
    private final Object operationLock = new Object();
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();
    public long revision() { return revision.get(); }

    public ClientRepository(Context context) throws Exception {
        this.context = context.getApplicationContext();
        rootDir = new File(this.context.getFilesDir(), "nevermute");
        packagesDir = new File(rootDir, "packages");
        inboxDir = new File(rootDir, "inbox");
        packagesDir.mkdirs(); inboxDir.mkdirs();
        stateFile = new File(rootDir, "state.json");
        if (stateFile.exists()) state = JsonParser.parseString(read(stateFile)).getAsJsonObject();
        else state = new JsonObject();
        for (String key : new String[]{"networks","channels","posts","jobs","folders"})
            if (!state.has(key) || !state.get(key).isJsonArray()) state.add(key, new JsonArray());
        if (!state.has("ui")) state.add("ui", new JsonObject());
        if (!state.has("draft")) state.add("draft", new JsonObject());
        if (networks().isEmpty()) addNetwork(Protocol.defaultNetwork());
        if (folders().isEmpty()) { folders().add("General"); save(); }
    }

    public synchronized JsonArray networks() { return state.getAsJsonArray("networks"); }
    public synchronized JsonArray channels() { return state.getAsJsonArray("channels"); }
    public synchronized JsonArray posts() { return state.getAsJsonArray("posts"); }
    public synchronized JsonArray jobs() { return state.getAsJsonArray("jobs"); }
    public synchronized JsonArray folders() { return state.getAsJsonArray("folders"); }
    public synchronized JsonObject channel(String id) { return find(channels(), id); }
    public synchronized JsonObject post(String id) { return find(posts(), id); }
    public synchronized JsonObject network(String id) {
        JsonObject record = find(networks(), id);
        return record == null ? null : record.getAsJsonObject("config");
    }
    public synchronized void save() throws Exception {
        writeAtomic(stateFile, GSON.toJson(state));
        revision.incrementAndGet();
    }
    public synchronized String addNetwork(JsonObject config) throws Exception {
        Protocol.validateNetwork(config);
        String id = Protocol.networkId(config);
        JsonObject item = new JsonObject(); item.addProperty("id", id); item.add("config", config.deepCopy());
        upsert(networks(), item); save(); return id;
    }
    public synchronized void registerChannel(JsonObject channel) throws Exception {
        JsonObject old = channel(text(channel,"id"));
        if (old != null) {
            for (Map.Entry<String,JsonElement> e : channel.entrySet()) old.add(e.getKey(), e.getValue());
        } else {
            defaults(channel); channels().add(channel);
        }
        save();
    }
    public synchronized void registerPost(JsonObject post) throws Exception {
        if (!post.has("markdown") && post.has("text")) post.add("markdown", post.get("text"));
        if (!post.has("channel_id")) post.addProperty("channel_id", text(post,"network_id") + "." + text(post,"author_id"));
        if (!post.has("id")) post.addProperty("id", text(post,"channel_id") + "." + text(post,"search_key"));
        if (!post.has("cached_at")) post.addProperty("cached_at", System.currentTimeMillis());
        upsert(posts(), post);
        JsonObject channel = channel(text(post,"channel_id"));
        if (bool(channel,"owned") && number(post,"index",-1)>number(channel,"last_index",-1)) channel.addProperty("last_index",number(post,"index",-1));
        save();
    }
    public synchronized void putJob(String id, String title, String status, String detail) throws Exception {
        JsonObject j = new JsonObject(); j.addProperty("id",id); j.addProperty("title",title);
        j.addProperty("status",status); j.addProperty("detail",detail); j.addProperty("updated",System.currentTimeMillis());
        upsert(jobs(),j); save();
    }
    public File packageDir(JsonObject post) { return new File(text(post,"path")); }

    public JsonObject createChannel(String networkId, String name, String description, String password) throws Exception {
        synchronized(operationLock) {
        JsonObject config = network(networkId);
        if (config == null) throw new IOException("Select an available network first.");
        JsonObject identity = Protocol.createIdentity(config, name, description, password);
        String id = text(identity,"network_id") + "." + text(identity,"author_id");
        File identities = new File(rootDir,"identities"); identities.mkdirs();
        File secret = new File(identities,id + ".enc");
        encryptIdentity(secret, identity);
        JsonObject channel = new JsonObject();
        channel.addProperty("id",id); channel.addProperty("network_id",text(identity,"network_id"));
        channel.addProperty("author_id",text(identity,"author_id")); channel.addProperty("public_key",text(identity,"public_key"));
        channel.addProperty("name",name); channel.addProperty("description",description);
        channel.addProperty("owned",true); channel.addProperty("identity_file",secret.getAbsolutePath());
        channel.addProperty("root_search_key",Protocol.searchKey(identity,0)); channel.addProperty("last_index",-1);
        channel.addProperty("channel_config_hash",Protocol.sha256(Protocol.canonicalBytes(identity.getAsJsonObject("channel_config"))));
        defaults(channel);
        File directory=new File(packagesDir,id+"."+Protocol.searchKey(identity,0));
        File staging=new File(inboxDir,"prepare-"+UUID.randomUUID());
        try {
            JsonObject previewLimits=config.getAsJsonObject("preview");
            Protocol.preparePackage(staging,config,identity,0,
                    boundedText(name,number(previewLimits,"title_codepoints",160)),
                    boundedText("Root publication for "+name,number(previewLimits,"short_codepoints",200)),
                    boundedText(description,number(previewLimits,"long_codepoints",800)),
                    "# "+name+"\n\n"+description,new JsonArray(),Collections.emptyList(),Collections.emptyMap());
            commitPrepared(staging,directory);
        } finally { deleteImportStage(staging); }
        JsonObject root=publicPost(directory,"Ready locally");root.addProperty("root",true);root.addProperty("owned",true);
        channel.addProperty("last_index",0);synchronized(this){channels().add(channel);registerPost(root);}
        return channel;
        }
    }

    public synchronized JsonObject identity(JsonObject channel) throws Exception {
        if (!bool(channel,"owned")) throw new IOException("Publishing is available only in an owned channel.");
        return decryptIdentity(new File(text(channel,"identity_file")));
    }

    public JsonObject preparePost(String channelId, String title, String shortText, String longText,
            String markdown, int historyCount, List<File> attachments, Map<String,byte[]> images) throws Exception {
        synchronized(operationLock) {
        JsonObject channel = channel(channelId);
        if (channel == null) throw new IOException("Channel was not found.");
        JsonObject identity = identity(channel);
        long index = channel.has("last_index") ? channel.get("last_index").getAsLong() + 1 : 0;
        JsonArray previous = new JsonArray();
        List<JsonObject> history = channelPosts(channelId);
        for (int n = 0; n < Math.min(historyCount,history.size()); n++) {
            JsonObject p = history.get(n); JsonObject link = new JsonObject();
            link.addProperty("index",text(p,"index")); link.addProperty("search_key",text(p,"search_key")); previous.add(link);
        }
        File directory = new File(packagesDir, channelId + "." + Protocol.searchKey(identity,index));
        if(directory.exists()) {
            boolean complete=false;
            try { Protocol.verifyPackage(directory,true);complete=true; } catch(Exception incomplete) { }
            if(complete) {
                JsonObject recovered=publicPost(directory,"Recovered signed package");recovered.addProperty("owned",true);
                synchronized(this){channel.addProperty("last_index",index);registerPost(recovered);save();}
                throw new IOException("Recovered a previously signed post at index "+index+". It is now listed. Your draft is retained; prepare it again to use the next index.");
            } else {
                File recovery=new File(rootDir,"recovery");recovery.mkdirs();
                Files.move(directory.toPath(),new File(recovery,directory.getName()+"-"+UUID.randomUUID()).toPath());
            }
        }
        File staging=new File(inboxDir,"prepare-"+UUID.randomUUID());JsonObject prepared;
        try {
            prepared=Protocol.preparePackage(staging, network(text(channel,"network_id")), identity, index,
                    title,shortText,longText,markdown,previous,attachments,images);
            commitPrepared(staging,directory);
        } finally { deleteImportStage(staging); }
        JsonObject post = publicPost(directory, "Ready locally");
        for (Map.Entry<String,JsonElement> e : prepared.entrySet()) if (!post.has(e.getKey())) post.add(e.getKey(),e.getValue());
        post.addProperty("owned",true); post.addProperty("status","Ready locally");
        synchronized(this){channel.addProperty("last_index",index);registerPost(post);save();}return post;
        }
    }

    public synchronized List<JsonObject> channelPosts(String channelId) {
        List<JsonObject> items = new ArrayList<>();
        for (JsonElement e : posts()) { JsonObject p=e.getAsJsonObject(); if (channelId.equals(text(p,"channel_id"))) items.add(p); }
        items.sort((a,b)->Long.compare(number(b,"index",0),number(a,"index",0))); return items;
    }

    public JsonObject importPackage(File directory) throws Exception { return importPackage(directory,false); }
    public JsonObject importPackage(File directory, boolean verifyContent) throws Exception {
        synchronized(operationLock) {
        Protocol.verifyPackage(directory,verifyContent);
        JsonObject incoming = publicPost(directory,verifyContent ? "Publication verified" : "Preview verified");
        String id = text(incoming,"id"); File destination = new File(packagesDir,id);
        JsonObject incomingSigned=JsonParser.parseString(read(new File(directory,"config/post.json"))).getAsJsonObject().getAsJsonObject("signed");
        validatePresentFiles(directory,incomingSigned);
        String channelId=text(incoming,"channel_id");
        JsonObject knownChannel=channel(channelId);
        if(knownChannel!=null&&knownChannel.has("channel_config_hash")&&!text(knownChannel,"channel_config_hash").equals(text(incomingSigned,"channel_config_hash")))
            throw new IOException("Channel configuration conflict: this author previously established a different channel configuration.");
        File oldPost=new File(destination,"config/post.json"),newPost=new File(directory,"config/post.json");
        if(oldPost.exists()&&!Protocol.sha256File(oldPost).equals(Protocol.sha256File(newPost)))
            throw new IOException("Conflicting signed publication for the same address. The local package has been preserved.");
        File oldReadme=new File(destination,"README.json"),newReadme=new File(directory,"README.json");
        if(oldReadme.exists()&&newReadme.exists()&&!Protocol.sha256File(oldReadme).equals(Protocol.sha256File(newReadme)))
            throw new IOException("Conflicting package manifest for the same address. The local package has been preserved.");
        if (!directory.getCanonicalFile().equals(destination.getCanonicalFile())) copyTree(directory,destination);
        incoming.addProperty("path",destination.getAbsolutePath());
        JsonObject network = JsonParser.parseString(read(new File(destination,"config/network.json"))).getAsJsonObject();
        addNetwork(network);
        JsonObject channelConfig = JsonParser.parseString(read(new File(destination,"config/channel.json"))).getAsJsonObject();
        if (channel(channelId)==null) {
            JsonObject c = new JsonObject(); c.addProperty("id",channelId); c.addProperty("network_id",text(incoming,"network_id"));
            c.addProperty("author_id",text(incoming,"author_id")); c.addProperty("public_key",text(incoming,"public_key"));
            c.addProperty("name",value(channelConfig,"name","Imported channel"));
            c.addProperty("description",value(channelConfig,"description",""));
            c.addProperty("root_search_key",text(channelConfig,"root_search_key")); c.addProperty("owned",false);
            c.addProperty("channel_config_hash",text(incomingSigned,"channel_config_hash"));
            defaults(c);synchronized(this){channels().add(c);}
        }
        JsonObject existing = post(id);
        if (existing!=null) {
            for(Map.Entry<String,JsonElement> e:existing.entrySet())if(!incoming.has(e.getKey()))incoming.add(e.getKey(),e.getValue());
            if(existing.has("owned"))incoming.add("owned",existing.get("owned"));
            if(bool(existing,"owned")&&existing.has("status"))incoming.add("status",existing.get("status"));
        }
        registerPost(incoming); return incoming;
        }
    }

    public JsonObject importZip(InputStream input) throws Exception {
        File stage = new File(inboxDir,"import-" + System.currentTimeMillis()); stage.mkdirs();
        try {
        long total=0; int count=0; String base=stage.getCanonicalPath()+File.separator;
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry; byte[] buffer=new byte[32768];
            while ((entry=zip.getNextEntry())!=null) {
                if (++count>100000) throw new IOException("This archive exceeds the local import entry limit.");
                File out=new File(stage,entry.getName());
                if (!out.getCanonicalPath().startsWith(base) || entry.getName().contains("\\")) throw new IOException("Unsafe archive path.");
                if(entry.isDirectory()){out.mkdirs();continue;} out.getParentFile().mkdirs();
                try(FileOutputStream stream=new FileOutputStream(out)){ int n;while((n=zip.read(buffer))!=-1){ total+=n;
                    if(total>1073741824L)throw new IOException("This archive exceeds the 1 GiB local import budget."); stream.write(buffer,0,n);}}
            }
        }
        File packageRoot=stage;
        if(!new File(packageRoot,"config/post.json").exists()){
            File[] dirs=stage.listFiles(File::isDirectory);
            if(dirs!=null&&dirs.length==1)packageRoot=dirs[0];
        }
        return importPackage(packageRoot,true);
        } finally { deleteImportStage(stage); }
    }

    public File zipPost(JsonObject post) throws Exception {
        File output=new File(context.getCacheDir(),"NeverMute-"+text(post,"index")+"-"+System.currentTimeMillis()+".zip");
        File base=packageDir(post);Protocol.verifyPackage(base,true);
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(output))){zipTree(base,base,zip);} return output;
    }

    public String exportBackup(String channelId,String password) throws Exception {
        synchronized(operationLock) {
        if(password.length()<8)throw new IOException("Use a backup password of at least 8 characters.");
        JsonObject channel=channel(channelId); JsonObject clear=new JsonObject();
        clear.addProperty("protocol","NeverMute/backup-data/v1"); clear.add("identity",identity(channel));
        clear.add("network",network(text(channel,"network_id")).deepCopy()); clear.add("channel",channel.deepCopy());
        byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);byte[] nonce=new byte[12];new SecureRandom().nextBytes(nonce);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,passwordKey(password,salt),new GCMParameterSpec(128,nonce));
        byte[] ciphertext=cipher.doFinal(GSON.toJson(clear).getBytes(StandardCharsets.UTF_8));
        JsonObject envelope=new JsonObject();envelope.addProperty("protocol","NeverMute/encrypted-backup/v1");
        envelope.addProperty("kdf","PBKDF2-HMAC-SHA256");envelope.addProperty("iterations",250000);
        envelope.addProperty("salt",b64(salt));envelope.addProperty("nonce",b64(nonce));envelope.addProperty("ciphertext",b64(ciphertext));
        return GSON.toJson(envelope);
        }
    }

    public JsonObject restoreBackup(String encoded,String password) throws Exception {
        synchronized(operationLock) {
        JsonObject backup=JsonParser.parseString(encoded).getAsJsonObject();
        if(!"NeverMute/encrypted-backup/v1".equals(text(backup,"protocol")) || number(backup,"iterations",0)!=250000)
            throw new IOException("Unsupported backup format.");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE,passwordKey(password,unb64(text(backup,"salt"))),new GCMParameterSpec(128,unb64(text(backup,"nonce"))));
        JsonObject clear=JsonParser.parseString(new String(cipher.doFinal(unb64(text(backup,"ciphertext"))),StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject identity=clear.getAsJsonObject("identity");JsonObject network=clear.getAsJsonObject("network");
        if(!Protocol.networkId(network).equals(text(identity,"network_id")) || !Protocol.sha256(Protocol.unhex(text(identity,"public_key"))).equals(text(identity,"author_id")))
            throw new IOException("Backup identity does not match its network or key.");
        byte[] challenge="NeverMute/restore-check/v1".getBytes(StandardCharsets.UTF_8);
        if(!Protocol.verify(Protocol.unhex(text(identity,"public_key")),challenge,Protocol.sign(Protocol.unhex(text(identity,"private_seed")),challenge))
                || !Protocol.searchKey(identity,0).equals(text(identity.getAsJsonObject("channel_config"),"root_search_key")))
            throw new IOException("Backup signing key or channel secret is inconsistent.");
        addNetwork(network); JsonObject channel=clear.getAsJsonObject("channel");
        String id=text(identity,"network_id")+"."+text(identity,"author_id");channel.addProperty("id",id);channel.addProperty("owned",true);
        JsonObject oldChannel=channel(id);
        if(oldChannel!=null){
            String incomingHash=Protocol.sha256(Protocol.canonicalBytes(identity.getAsJsonObject("channel_config")));
            if(oldChannel.has("channel_config_hash")&&!text(oldChannel,"channel_config_hash").equals(incomingHash))throw new IOException("Backup conflicts with the channel configuration already pinned on this device.");
            channel.addProperty("last_index",Math.max(number(channel,"last_index",-1),number(oldChannel,"last_index",-1)));
        }
        File folder=new File(rootDir,"identities");folder.mkdirs();File secret=new File(folder,id+".enc");encryptIdentity(secret,identity);
        channel.addProperty("identity_file",secret.getAbsolutePath());registerChannel(channel);return channel;
        }
    }

    public void createLocalSample() throws Exception {
        String net=text(networks().get(0).getAsJsonObject(),"id");
        JsonObject c=createChannel(net,"Welcome to NeverMute","A local, signed walkthrough. This example has not been announced to the P2P network.","local-example-"+UUID.randomUUID());
        synchronized(this){c.addProperty("sample",true);c.addProperty("owned",false);c.addProperty("name","Local walkthrough");
        for(JsonObject p:channelPosts(text(c,"id")))p.addProperty("sample",true);save();}
    }

    public synchronized void removeChannel(String id) throws Exception {
        JsonArray kept=new JsonArray();for(JsonElement e:channels())if(!id.equals(text(e.getAsJsonObject(),"id")))kept.add(e);
        state.add("channels",kept);save();
    }

    private JsonObject publicPost(File dir,String status) throws Exception {
        JsonObject signed=JsonParser.parseString(read(new File(dir,"config/post.json"))).getAsJsonObject().getAsJsonObject("signed");
        JsonObject preview=JsonParser.parseString(read(new File(dir,"preview/preview.json"))).getAsJsonObject();
        JsonObject p=new JsonObject();
        for(String key:new String[]{"network_id","author_id","public_key","index","kind","search_key","lookup_salt","next_search_key","channel_config_hash","content_index"})if(signed.has(key))p.add(key,signed.get(key));
        String channelId=text(p,"network_id")+"."+text(p,"author_id");p.addProperty("channel_id",channelId);p.addProperty("id",channelId+"."+text(p,"search_key"));
        p.addProperty("title",value(preview,"title","Untitled"));p.addProperty("short_preview",value(preview,"short_preview",""));p.addProperty("long_preview",value(preview,"long_preview",""));
        File text=new File(dir,"preview/text.md");p.addProperty("markdown",text.exists()?read(text):"");
        p.addProperty("path",dir.getAbsolutePath());p.addProperty("status",status);p.addProperty("verification","Publication verified".equals(status)?"fully_verified":"preview_verified");p.addProperty("cached_at",System.currentTimeMillis());return p;
    }

    private static void defaults(JsonObject c){
        if(!c.has("folder"))c.addProperty("folder","General");if(!c.has("cache_mode"))c.addProperty("cache_mode","latest");
        if(!c.has("cache_n"))c.addProperty("cache_n",24);if(!c.has("cache_days"))c.addProperty("cache_days",30);
        if(!c.has("cache_content"))c.addProperty("cache_content",false);if(!c.has("post_limit_bytes"))c.addProperty("post_limit_bytes",268435456L);
        if(!c.has("cache_limit_bytes"))c.addProperty("cache_limit_bytes",1073741824L);
    }
    private static String boundedText(String value,long limit) {
        if(value==null)return "";int count=value.codePointCount(0,value.length());
        return count<=limit?value:value.substring(0,value.offsetByCodePoints(0,(int)Math.min(Integer.MAX_VALUE,limit)));
    }
    private void commitPrepared(File staging,File destination)throws Exception {
        if(destination.exists())throw new IOException("A package already exists at this address; it has not been overwritten.");
        String base=packagesDir.getCanonicalPath()+File.separator;
        if(!destination.getCanonicalPath().startsWith(base)||!staging.getCanonicalPath().startsWith(inboxDir.getCanonicalPath()+File.separator))
            throw new IOException("Unsafe publication commit path.");
        try { Files.move(staging.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE); }
        catch(java.nio.file.AtomicMoveNotSupportedException unavailable) { Files.move(staging.toPath(),destination.toPath()); }
    }
    private static JsonObject find(JsonArray array,String id){for(JsonElement e:array){JsonObject o=e.getAsJsonObject();if(id.equals(text(o,"id")))return o;}return null;}
    private static void upsert(JsonArray array,JsonObject value){String id=text(value,"id");for(int i=0;i<array.size();i++)if(id.equals(text(array.get(i).getAsJsonObject(),"id"))){array.set(i,value);return;}array.add(value);}
    public static String text(JsonObject o,String key){return value(o,key,"");}
    public static String value(JsonObject o,String key,String fallback){return o!=null&&o.has(key)&&!o.get(key).isJsonNull()?o.get(key).getAsString():fallback;}
    public static boolean bool(JsonObject o,String key){return o!=null&&o.has(key)&&o.get(key).getAsBoolean();}
    public static long number(JsonObject o,String key,long fallback){try{return o!=null&&o.has(key)?o.get(key).getAsLong():fallback;}catch(Exception ignored){return fallback;}}
    public static String read(File file)throws IOException{return new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8);}
    public static void writeAtomic(File file,String value)throws IOException{file.getParentFile().mkdirs();File temp=new File(file.getParentFile(),file.getName()+".tmp");try(FileOutputStream out=new FileOutputStream(temp)){out.write(value.getBytes(StandardCharsets.UTF_8));out.getFD().sync();}try{Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(IOException ex){Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);}}
    private static void copyTree(File source,File dest)throws IOException{if(source.isDirectory()){dest.mkdirs();File[] children=source.listFiles();if(children!=null)for(File child:children)copyTree(child,new File(dest,child.getName()));}else{dest.getParentFile().mkdirs();Files.copy(source.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);}}
    private static void validatePresentFiles(File directory,JsonObject post)throws Exception{
        Set<String> allowed=new HashSet<>(Arrays.asList("config/post.json","README.json"));
        for(String key:new String[]{"config_files","preview_files"})for(JsonElement e:post.getAsJsonArray(key))allowed.add(text(e.getAsJsonObject(),"path"));
        File index=new File(directory,"content/index.json");
        if(index.exists()){
            allowed.add("content/index.json");JsonObject catalogue=Protocol.verifyContentIndex(directory,post.getAsJsonObject("content_index"));
            for(JsonElement e:catalogue.getAsJsonArray("files")){JsonObject f=e.getAsJsonObject();String path=text(f,"path");allowed.add(path);File payload=new File(directory,path);if(payload.exists()&&(payload.length()!=number(f,"size",-1)||!Protocol.sha256File(payload).equals(text(f,"sha256"))))throw new IOException("Downloaded file does not match its signed catalogue: "+path);}
        }
        try(java.util.stream.Stream<java.nio.file.Path> paths=Files.walk(directory.toPath())){Iterator<java.nio.file.Path> it=paths.iterator();while(it.hasNext()){java.nio.file.Path path=it.next();if(Files.isSymbolicLink(path))throw new IOException("Symbolic links are not allowed in publication storage.");if(Files.isRegularFile(path)){String relative=directory.toPath().relativize(path).toString().replace('\\','/');if(!allowed.contains(relative))throw new IOException("Undeclared file in downloaded package: "+relative);}}}
    }
    private void deleteImportStage(File stage)throws IOException{if(!stage.getCanonicalPath().startsWith(inboxDir.getCanonicalPath()+File.separator))throw new IOException("Unsafe import cleanup path");removeTree(stage);}
    private static void removeTree(File file)throws IOException{if(!file.exists())return;if(Files.isSymbolicLink(file.toPath())){Files.delete(file.toPath());return;}File[] children=file.listFiles();if(children!=null)for(File child:children)removeTree(child);Files.deleteIfExists(file.toPath());}
    private static void zipTree(File base,File file,ZipOutputStream zip)throws IOException{if(file.isDirectory()){File[]children=file.listFiles();if(children!=null)for(File child:children)zipTree(base,child,zip);}else{String name=base.toPath().relativize(file.toPath()).toString().replace('\\','/');zip.putNextEntry(new ZipEntry(name));Files.copy(file.toPath(),zip);zip.closeEntry();}}
    private SecretKey deviceKey()throws Exception{KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);if(!store.containsAlias(KEY_ALIAS)){KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());generator.generateKey();}return ((KeyStore.SecretKeyEntry)store.getEntry(KEY_ALIAS,null)).getSecretKey();}
    private void encryptIdentity(File file,JsonObject identity)throws Exception{Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,deviceKey());JsonObject o=new JsonObject();o.addProperty("nonce",b64(cipher.getIV()));o.addProperty("ciphertext",b64(cipher.doFinal(GSON.toJson(identity).getBytes(StandardCharsets.UTF_8))));writeAtomic(file,GSON.toJson(o));}
    private JsonObject decryptIdentity(File file)throws Exception{JsonObject o=JsonParser.parseString(read(file)).getAsJsonObject();Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,deviceKey(),new GCMParameterSpec(128,unb64(text(o,"nonce"))));return JsonParser.parseString(new String(c.doFinal(unb64(text(o,"ciphertext"))),StandardCharsets.UTF_8)).getAsJsonObject();}
    private static SecretKey passwordKey(String password,byte[]salt)throws Exception{PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt,250000,256);try{return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(),"AES");}finally{spec.clearPassword();}}
    private static String b64(byte[]v){return Base64.encodeToString(v,Base64.NO_WRAP);}
    private static byte[]unb64(String v){return Base64.decode(v,Base64.NO_WRAP);}
}
