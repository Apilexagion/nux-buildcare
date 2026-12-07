package cn.meijia.buildcare;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/** P5独立阶段源码：不含HTTP、数据库、删除/清理或本地冒充NAS的回退。 */
public final class NasArchiveStore {
    public enum StorageKind { NAS_NETWORK_MOUNT, LOCAL_FIXTURE_UNVERIFIED }
    public record MountProof(StorageKind kind,String identity,String fingerprint) {
        public boolean nasVerified(){return kind==StorageKind.NAS_NETWORK_MOUNT;}
    }
    public interface MountProbe { MountProof online(Path root,boolean write)throws IOException; }
    @FunctionalInterface public interface InputSource { InputStream open()throws IOException; }
    public record ArchiveSpec(String fileId,String projectId,long version,long bytes,String sha256) {}
    public record ArchiveReceipt(ArchiveSpec spec,String objectKey,String manifestKey,String manifestSha256,
            StorageKind storageKind,boolean nasVerified,String mountFingerprint,String verifiedAt,boolean recovered) {}
    public record VerifiedRead(ArchiveReceipt receipt,InputStream body)implements AutoCloseable {
        @Override public void close()throws IOException{body.close();}
    }
    public static final class ArchiveFailure extends IOException {
        private final String code;
        ArchiveFailure(String code){super(code,null);this.code=code;}
        public String code(){return code;}
    }
    enum Phase { STARTED,PART_DURABLE,VERIFIED }
    enum Checkpoint { STARTED,PART_DURABLE,OBJECT_RENAMED,VERIFIED }
    @FunctionalInterface interface FaultHook { void after(Checkpoint checkpoint)throws IOException; }
    private record Manifest(int formatVersion,Phase phase,ArchiveSpec spec,String objectKey,String attemptId,
            StorageKind storageKind,String storageIdentity,String mountFingerprint,String writtenAt) {}
    private record SavedManifest(String key,String sha256,Manifest value) {}
    private static final Gson JSON=new Gson();
    private static final long MAX_BYTES=52428800;
    private static final int MAX_MANIFEST_BYTES=16384,MAX_MANIFESTS=256;
    private static final ReentrantLock[] LOCKS=new ReentrantLock[64];
    static{Arrays.setAll(LOCKS,index->new ReentrantLock());}
    private final Path root;private final MountProbe probe;private final Clock clock;private final FaultHook hook;
    public NasArchiveStore(Path root,MountProbe probe,Clock clock){this(root,probe,clock,checkpoint->{});}
    NasArchiveStore(Path root,MountProbe probe,Clock clock,FaultHook hook){
        if(root==null||!root.isAbsolute()||!root.equals(root.normalize()))throw new IllegalArgumentException("NAS_ROOT_INVALID");
        this.root=root;this.probe=Objects.requireNonNull(probe);this.clock=Objects.requireNonNull(clock);this.hook=Objects.requireNonNull(hook);
    }
    public ArchiveReceipt archive(ArchiveSpec spec,InputSource source)throws ArchiveFailure{
        try{validate(spec);Objects.requireNonNull(source);try(Root handle=new Root(spec,true);ScopedLock lock=handle.lock()){
            List<SavedManifest> history=handle.manifests();String object=object(spec),part=stem(spec)+".part";
            if(handle.exists(object)){
                if(history.isEmpty())throw failure("NAS_MANIFEST_MISSING");handle.verifyObject(object,spec);handle.online(true);
                Optional<SavedManifest> complete=history.stream().filter(m->m.value().phase()==Phase.VERIFIED&&m.value().storageKind()==handle.proof.kind()&&m.value().mountFingerprint().equals(handle.proof.fingerprint())).findFirst();
                SavedManifest verified=complete.orElseGet(()->null);
                if(verified==null)verified=handle.manifest(Phase.VERIFIED,UUID.randomUUID().toString());
                return receipt(spec,verified,handle.proof,true);
            }
            String attempt=UUID.randomUUID().toString();
            if(handle.exists(part)){
                if(history.isEmpty())throw failure("NAS_MANIFEST_MISSING");
                try{handle.verifyObject(part,spec);}catch(ArchiveFailure mismatch){
                    if(!Set.of("NAS_SIZE_MISMATCH","NAS_SHA256_MISMATCH").contains(mismatch.code()))throw mismatch;
                    handle.move(part,stem(spec)+".retained-"+attempt+".part");throw failure("NAS_RESTART_REQUIRED_PART_RETAINED");
                }
                handle.manifest(Phase.PART_DURABLE,attempt);hook.after(Checkpoint.PART_DURABLE);
                return finish(handle,spec,part,attempt,true);
            }
            handle.manifest(Phase.STARTED,attempt);hook.after(Checkpoint.STARTED);
            try(InputStream input=source.open();FileChannel output=handle.create(part)){
                MessageDigest digest=digest();long total=0;byte[] buffer=new byte[65536];int count;
                while((count=input.read(buffer))!=-1){if(count==0)continue;total+=count;if(total>spec.bytes())throw failure("NAS_SIZE_MISMATCH");digest.update(buffer,0,count);ByteBuffer bytes=ByteBuffer.wrap(buffer,0,count);while(bytes.hasRemaining())output.write(bytes);}
                output.force(true);if(total!=spec.bytes())throw failure("NAS_SIZE_MISMATCH");if(!hex(digest.digest()).equals(spec.sha256()))throw failure("NAS_SHA256_MISMATCH");
            }
            handle.sync();handle.verifyObject(part,spec);handle.online(true);handle.manifest(Phase.PART_DURABLE,attempt);hook.after(Checkpoint.PART_DURABLE);
            return finish(handle,spec,part,attempt,false);
        }}catch(IOException|RuntimeException ex){throw sanitize(ex,"NAS_ARCHIVE_FAILED");}
    }
    private ArchiveReceipt finish(Root handle,ArchiveSpec spec,String part,String attempt,boolean recovered)throws IOException{
        handle.online(true);handle.move(part,object(spec));hook.after(Checkpoint.OBJECT_RENAMED);
        handle.verifyObject(object(spec),spec);handle.online(true);SavedManifest verified=handle.manifest(Phase.VERIFIED,attempt);hook.after(Checkpoint.VERIFIED);
        return receipt(spec,verified,handle.proof,recovered);
    }
    public VerifiedRead openVerified(ArchiveSpec spec)throws ArchiveFailure{return openVerified(spec,null,null);}
    /** Exact persisted receipt selection; validation and response retain the same open content handle. */
    public VerifiedRead openVerified(ArchiveSpec spec,String expectedManifestKey,String expectedManifestSha256)throws ArchiveFailure{
        Root handle=null;ScopedLock lock=null;FileChannel content=null;
        try{
            validate(spec);
            boolean exact=expectedManifestKey!=null||expectedManifestSha256!=null;
            if(exact&&(expectedManifestKey==null||expectedManifestSha256==null||!expectedManifestSha256.matches("[0-9a-f]{64}")))throw failure("NAS_RECEIPT_MISMATCH");
            handle=new Root(spec,false);lock=handle.lock();List<SavedManifest> history=handle.manifests();
            SavedManifest complete=history.stream().filter(m->m.value().phase()==Phase.VERIFIED&&(!exact||(spec.fileId().substring(0,2)+"/"+m.key()).equals(expectedManifestKey)&&m.sha256().equals(expectedManifestSha256))).findFirst().orElseThrow(()->failure(exact?"NAS_RECEIPT_MISMATCH":"NAS_NOT_VERIFIED"));
            content=handle.open(object(spec));handle.verifyChannel(content,object(spec),spec);handle.online(false);content.position(0);
            Root ownedRoot=handle;ScopedLock ownedLock=lock;FileChannel ownedContent=content;
            InputStream raw=Channels.newInputStream(content);
            InputStream guarded=new FilterInputStream(raw){private boolean closed;
                @Override public int read()throws IOException{try{return in.read();}catch(IOException ex){throw failure("NAS_HISTORY_READ_FAILED");}}
                @Override public int read(byte[] bytes,int offset,int length)throws IOException{try{return in.read(bytes,offset,length);}catch(IOException ex){throw failure("NAS_HISTORY_READ_FAILED");}}
                @Override public void close()throws IOException{if(closed)return;closed=true;IOException failed=null;try{ownedContent.close();}catch(IOException ex){failed=ex;}try{ownedLock.close();}catch(IOException ex){failed=ex;}try{ownedRoot.close();}catch(IOException ex){failed=ex;}if(failed!=null)throw failure("NAS_HISTORY_CLOSE_FAILED");}
            };
            return new VerifiedRead(receipt(spec,complete,handle.proof,true),guarded);
        }catch(IOException|RuntimeException ex){closeQuietly(content);closeQuietly(lock);closeQuietly(handle);throw sanitize(ex,"NAS_HISTORY_READ_FAILED");}
    }
    private ArchiveReceipt receipt(ArchiveSpec spec,SavedManifest manifest,MountProof proof,boolean recovered){return new ArchiveReceipt(spec,spec.fileId().substring(0,2)+"/"+object(spec),spec.fileId().substring(0,2)+"/"+manifest.key(),manifest.sha256(),proof.kind(),proof.nasVerified(),proof.fingerprint(),clock.instant().toString(),recovered);}
    private final class Root implements AutoCloseable {
        final ArchiveSpec spec;final boolean writing;final Path shardPath;final SecureDirectoryStream<Path> base,shard;final FileChannel directory;final MountProof proof;
        Root(ArchiveSpec spec,boolean writing)throws IOException{
            this.spec=spec;this.writing=writing;safeAncestors(root);MountProof initial=probe.online(root,writing);validateProof(initial);
            DirectoryStream<Path> opened=Files.newDirectoryStream(root);if(!(opened instanceof SecureDirectoryStream<Path> secured)){opened.close();throw failure("NAS_SECURE_DIRECTORY_UNSUPPORTED");}
            SecureDirectoryStream<Path> child=null;FileChannel sync=null;
            try{
                base=secured;safeDirectory(base);String marker=new String(readRelative(base,root,".buildcare-nas-id",128),StandardCharsets.UTF_8);
                if(!marker.equals("buildcare-nas-v1\n"+initial.identity()+"\n"))throw failure("NAS_IDENTITY_MISMATCH");
                String prefix=spec.fileId().substring(0,2);shardPath=root.resolve(prefix);safeAncestors(shardPath);child=base.newDirectoryStream(Path.of(prefix),LinkOption.NOFOLLOW_LINKS);
                safeDirectory(child);BasicFileAttributes anchored=child.getFileAttributeView(BasicFileAttributeView.class).readAttributes();BasicFileAttributes named=Files.readAttributes(shardPath,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(!anchored.isDirectory()||!Objects.equals(anchored.fileKey(),named.fileKey())||anchored.fileKey()==null)throw failure("NAS_ROOT_CHANGED");
                sync=FileChannel.open(shardPath,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
                shard=child;directory=sync;proof=initial;online(writing);
            }catch(IOException|RuntimeException ex){closeQuietly(sync);closeQuietly(child);closeQuietly(secured);throw ex;}
        }
        void online(boolean write)throws IOException{MountProof current=probe.online(root,write);validateProof(current);if(!current.equals(proof))throw failure("NAS_MOUNT_CHANGED");}
        ScopedLock lock()throws IOException{
            ReentrantLock local=LOCKS[Math.floorMod((root.toString()+stem(spec)).hashCode(),LOCKS.length)];if(!local.tryLock())throw failure("NAS_ARCHIVE_BUSY");FileChannel channel=null;
            try{String key=stem(spec)+".lock";if(exists(key))regular(key);channel=channel(key,writing?Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS):Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));regular(key);FileLock acquired=channel.tryLock(0,1,!writing);if(acquired==null)throw failure("NAS_ARCHIVE_BUSY");return new ScopedLock(local,channel,acquired);}
            catch(OverlappingFileLockException ex){closeQuietly(channel);local.unlock();throw failure("NAS_ARCHIVE_BUSY");}
            catch(IOException|RuntimeException ex){closeQuietly(channel);local.unlock();throw ex;}
        }
        FileChannel channel(String key,Set<? extends OpenOption> options)throws IOException{
            key(key);SeekableByteChannel value=shard.newByteChannel(Path.of(key),options,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            if(!(value instanceof FileChannel file)){value.close();throw failure("NAS_DURABLE_CHANNEL_UNSUPPORTED");}return file;
        }
        FileChannel create(String key)throws IOException{online(true);return channel(key,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS));}
        FileChannel open(String key)throws IOException{regular(key);return channel(key,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));}
        boolean exists(String key)throws IOException{key(key);try{shard.getFileAttributeView(Path.of(key),BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();return true;}catch(NoSuchFileException ex){return false;}}
        void regular(String key)throws IOException{checkRegular(shard,shardPath,key);}
        void sync()throws IOException{directory.force(true);}
        void move(String from,String to)throws IOException{regular(from);if(exists(to))throw failure("NAS_DESTINATION_EXISTS");online(true);shard.move(Path.of(from),shard,Path.of(to));sync();regular(to);}
        void verifyObject(String key,ArchiveSpec expected)throws IOException{try(FileChannel channel=open(key)){verifyChannel(channel,key,expected);}}
        void verifyChannel(FileChannel channel,String key,ArchiveSpec expected)throws IOException{
            regular(key);if(channel.size()!=expected.bytes())throw failure("NAS_SIZE_MISMATCH");channel.position(0);MessageDigest digest=digest();ByteBuffer buffer=ByteBuffer.allocate(65536);long total=0;int count;
            while((count=channel.read(buffer))!=-1){if(count==0)continue;total+=count;if(total>expected.bytes())throw failure("NAS_SIZE_MISMATCH");buffer.flip();digest.update(buffer);buffer.clear();}
            if(total!=expected.bytes())throw failure("NAS_SIZE_MISMATCH");if(!hex(digest.digest()).equals(expected.sha256()))throw failure("NAS_SHA256_MISMATCH");regular(key);
        }
        List<SavedManifest> manifests()throws IOException{
            List<SavedManifest> result=new ArrayList<>();String prefix=stem(spec)+".manifest-";
            try(DirectoryStream<Path> listing=shard.newDirectoryStream(Path.of("."),LinkOption.NOFOLLOW_LINKS)){
                for(Path entry:listing){String key=entry.getFileName().toString();if(!key.startsWith(prefix)||!key.endsWith(".json"))continue;if(result.size()>=MAX_MANIFESTS)throw failure("NAS_MANIFEST_LIMIT");
                    byte[] data=readRelative(shard,shardPath,key,MAX_MANIFEST_BYTES);Manifest value;
                    try{value=JSON.fromJson(JsonParser.parseString(new String(data,StandardCharsets.UTF_8)),Manifest.class);validate(value.spec());UUID.fromString(value.attemptId());Instant.parse(value.writtenAt());}
                    catch(RuntimeException|IOException ex){throw failure("NAS_MANIFEST_INVALID");}
                    if(value.formatVersion()!=1||value.phase()==null||!spec.equals(value.spec())||!object(spec).equals(value.objectKey())||!manifestKey(spec,value.attemptId(),value.phase()).equals(key)||!proof.identity().equals(value.storageIdentity())||value.storageKind()==null||value.mountFingerprint()==null||!value.mountFingerprint().matches("[0-9a-f]{64}"))throw failure("NAS_MANIFEST_SPEC_CONFLICT");
                    result.add(new SavedManifest(key,sha256(data),value));
                }
            }return List.copyOf(result);
        }
        SavedManifest manifest(Phase phase,String attempt)throws IOException{
            online(true);Manifest value=new Manifest(1,phase,spec,object(spec),attempt,proof.kind(),proof.identity(),proof.fingerprint(),clock.instant().toString());byte[] data=JSON.toJson(value).getBytes(StandardCharsets.UTF_8);String key=manifestKey(spec,attempt,phase),part=key+".part";
            if(exists(key))throw failure("NAS_MANIFEST_EXISTS");try(FileChannel output=create(part)){ByteBuffer bytes=ByteBuffer.wrap(data);while(bytes.hasRemaining())output.write(bytes);output.force(true);}sync();move(part,key);
            byte[] readback=readRelative(shard,shardPath,key,MAX_MANIFEST_BYTES);if(!Arrays.equals(data,readback))throw failure("NAS_MANIFEST_READBACK_MISMATCH");online(true);return new SavedManifest(key,sha256(data),value);
        }
        @Override public void close()throws IOException{IOException error=null;try{directory.close();}catch(IOException ex){error=ex;}try{shard.close();}catch(IOException ex){error=ex;}try{base.close();}catch(IOException ex){error=ex;}if(error!=null)throw error;}
    }
    private static final class ScopedLock implements AutoCloseable {
        final ReentrantLock local;final FileChannel channel;final FileLock file;
        ScopedLock(ReentrantLock local,FileChannel channel,FileLock file){this.local=local;this.channel=channel;this.file=file;}
        @Override public void close()throws IOException{try{try{file.close();}finally{channel.close();}}finally{local.unlock();}}
    }
    static void safeAncestors(Path path)throws IOException{
        if(!path.isAbsolute()||!path.equals(path.normalize()))throw failure("NAS_PATH_INVALID");Path cursor=path.getRoot();
        for(Path segment:path){cursor=cursor.resolve(segment);BasicFileAttributes a=Files.readAttributes(cursor,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(a.isSymbolicLink()||a.isOther()||!a.isDirectory())throw failure("NAS_PATH_LINK_REJECTED");}
        if(!path.toRealPath().equals(path))throw failure("NAS_PATH_LINK_REJECTED");
    }
    private static void safeDirectory(SecureDirectoryStream<Path> directory)throws IOException{
        PosixFileAttributeView view=directory.getFileAttributeView(PosixFileAttributeView.class);
        if(view==null)throw failure("NAS_DIRECTORY_PERMISSIONS_UNVERIFIED");Set<PosixFilePermission> permissions=view.readAttributes().permissions();
        if(permissions.contains(PosixFilePermission.GROUP_WRITE)||permissions.contains(PosixFilePermission.OTHERS_WRITE))throw failure("NAS_DIRECTORY_PERMISSIONS_UNSAFE");
    }
    private static void checkRegular(SecureDirectoryStream<Path> directory,Path absolute,String key)throws IOException{
        key(key);BasicFileAttributes anchored=directory.getFileAttributeView(Path.of(key),BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();BasicFileAttributes named=Files.readAttributes(absolute.resolve(key),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!anchored.isRegularFile()||anchored.isSymbolicLink()||anchored.isOther()||anchored.fileKey()==null||!Objects.equals(anchored.fileKey(),named.fileKey()))throw failure("NAS_FILE_LINK_REJECTED");
        try{if(((Number)Files.getAttribute(absolute.resolve(key),"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1)throw failure("NAS_HARDLINK_REJECTED");}
        catch(UnsupportedOperationException ex){throw failure("NAS_LINK_SAFETY_UNSUPPORTED");}
    }
    private static byte[] readRelative(SecureDirectoryStream<Path> directory,Path absolute,String key,int maximum)throws IOException{
        checkRegular(directory,absolute,key);try(SeekableByteChannel channel=directory.newByteChannel(Path.of(key),Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));InputStream input=Channels.newInputStream(channel)){
            byte[] data=input.readNBytes(maximum+1);if(data.length>maximum)throw failure("NAS_METADATA_TOO_LARGE");checkRegular(directory,absolute,key);return data;
        }
    }
    static void validate(ArchiveSpec spec)throws ArchiveFailure{if(spec==null||!uuid(spec.fileId())||!uuid(spec.projectId())||spec.version()<1||spec.version()>1000000000L||spec.bytes()<1||spec.bytes()>MAX_BYTES||spec.sha256()==null||!spec.sha256().matches("[0-9a-f]{64}"))throw failure("NAS_SPEC_INVALID");}
    private static void validateProof(MountProof proof)throws ArchiveFailure{if(proof==null||proof.kind()==null||!uuid(proof.identity())||proof.fingerprint()==null||!proof.fingerprint().matches("[0-9a-f]{64}"))throw failure("NAS_MOUNT_PROOF_INVALID");}
    private static boolean uuid(String value){return value!=null&&value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");}
    private static void key(String key)throws ArchiveFailure{if(key==null||key.length()>220||!key.matches("[a-z0-9._-]+")||key.equals(".")||key.equals(".."))throw failure("NAS_KEY_INVALID");}
    private static String stem(ArchiveSpec spec){return spec.fileId()+"-v"+spec.version();}
    private static String object(ArchiveSpec spec){return stem(spec)+".blob";}
    private static String manifestKey(ArchiveSpec spec,String attempt,Phase phase){return stem(spec)+".manifest-"+attempt+"-"+phase.name().toLowerCase(Locale.ROOT)+".json";}
    static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){throw new IllegalStateException("SHA256_UNAVAILABLE");}}
    static String hex(byte[] data){return HexFormat.of().formatHex(data);}
    static String sha256(byte[] data){return hex(digest().digest(data));}
    static ArchiveFailure failure(String code){return new ArchiveFailure(code);}
    private static ArchiveFailure sanitize(Exception ex,String fallback){return failure(ex instanceof ArchiveFailure safe?safe.code():fallback);}
    private static void closeQuietly(AutoCloseable resource){if(resource!=null)try{resource.close();}catch(Exception ignored){}}
}
