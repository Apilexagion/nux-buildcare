package cn.meijia.buildcare;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Called only after FileService's current identity/project/resource authorization. No remote URL or path leaves this class. */
@Component
public final class FileContentResolver {
    public record OpenContent(InputStream body,long bytes)implements AutoCloseable{
        @Override public void close()throws IOException{body.close();}
    }
    private record Source(String file,String project,long version,String state,long bytes,String sha){}
    private record Archived(String object,String file,String project,long version,String variant,long bytes,String sha,String state,String receipt,
            String receiptObject,String receiptFile,String receiptProject,long receiptVersion,String receiptVariant,long receiptBytes,String receiptSha,
            String objectKey,String manifestKey,String manifestSha,String kind,boolean verified,String fingerprint,String owner){}
    private final JdbcTemplate jdbc;private final FileStore local;private final NasHistoryProvider nas;
    @Autowired public FileContentResolver(JdbcTemplate jdbc,FileStore local,ObjectProvider<NasHistoryProvider> providers){this(jdbc,local,providers.getIfAvailable());}
    FileContentResolver(JdbcTemplate jdbc,FileStore local,NasHistoryProvider nas){this.jdbc=jdbc;this.local=local;this.nas=nas;}

    public OpenContent open(String file,String expectedProject,String variant){
        FileStore.identifier(file);FileStore.identifier(expectedProject);
        String upper=switch(variant){case "original"->"ORIGINAL";case "thumbnail"->"THUMBNAIL";case "preview"->"PREVIEW";default->throw unavailable();};
        List<Source> sources=jdbc.query("SELECT project_id,storage_version,storage_state,byte_size,sha256 FROM files WHERE id=?",(r,n)->new Source(file,r.getString(1),r.getLong(2),r.getString(3),r.getLong(4),r.getString(5)),file);
        if(sources.size()!=1)throw unavailable();Source source=sources.get(0);
        if(!expectedProject.equals(source.project())||source.version()!=1||source.bytes()<1||!hash(source.sha()))throw unavailable();
        List<Archived> objects=jdbc.query("SELECT o.*,r.object_id r_object,r.file_id r_file,r.project_id r_project,r.storage_version r_version,r.variant r_variant,r.byte_size r_bytes,r.sha256 r_sha,r.object_key,r.manifest_key,r.manifest_sha256,r.storage_kind,r.nas_verified,r.mount_fingerprint,r.lease_owner FROM file_archive_objects o LEFT JOIN file_archive_receipts r ON r.id=o.receipt_id WHERE o.file_id=? AND o.storage_version=? AND o.variant=?",(r,n)->new Archived(r.getString("id"),r.getString("file_id"),r.getString("project_id"),r.getLong("storage_version"),r.getString("variant"),r.getLong("byte_size"),r.getString("sha256"),r.getString("archive_state"),r.getString("receipt_id"),r.getString("r_object"),r.getString("r_file"),r.getString("r_project"),r.getLong("r_version"),r.getString("r_variant"),r.getLong("r_bytes"),r.getString("r_sha"),r.getString("object_key"),r.getString("manifest_key"),r.getString("manifest_sha256"),r.getString("storage_kind"),r.getBoolean("nas_verified"),r.getString("mount_fingerprint"),r.getString("lease_owner")),file,source.version(),upper);
        if(objects.size()>1)throw unavailable();Archived archived=objects.isEmpty()?null:objects.get(0);
        if(archived!=null)validateObject(source,upper,archived);
        boolean requiresNas=Set.of("NAS_VERIFIED","CLEAN_ELIGIBLE","WEDRIVE_REMOVED").contains(source.state());
        if(archived!=null&&("NAS_VERIFIED".equals(archived.state())||archived.receipt()!=null))return archived(source,archived);
        if(requiresNas)throw unavailable();
        return local(source,variant,archived);
    }
    private static void validateObject(Source source,String variant,Archived a){
        if(!uuid(a.object())||!source.file().equals(a.file())||!source.project().equals(a.project())||a.version()!=source.version()||!variant.equals(a.variant())||a.bytes()<1||a.bytes()>FileService.MAX_BYTES||!hash(a.sha()))throw unavailable();
        if("ORIGINAL".equals(variant)&&(!a.object().equals(source.file())||a.bytes()!=source.bytes()||!a.sha().equals(source.sha())))throw unavailable();
        if(!"ORIGINAL".equals(variant)&&a.object().equals(source.file()))throw unavailable();
    }
    private OpenContent archived(Source source,Archived a){
        if(!"NAS_VERIFIED".equals(a.state())||!uuid(a.receipt())||!a.object().equals(a.receiptObject())||!source.file().equals(a.receiptFile())||!source.project().equals(a.receiptProject())||a.version()!=a.receiptVersion()||!a.variant().equals(a.receiptVariant())||a.bytes()!=a.receiptBytes()||!a.sha().equals(a.receiptSha())||!"NAS_NETWORK_MOUNT".equals(a.kind())||!a.verified()||!hash(a.manifestSha())||!hash(a.fingerprint())||!uuid(a.owner()))throw unavailable();
        String prefix=a.object().substring(0,2)+"/"+a.object()+"-v"+a.version();
        if(!(prefix+".blob").equals(a.objectKey())||a.manifestKey()==null||!a.manifestKey().matches(java.util.regex.Pattern.quote(prefix)+"\\.manifest-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-verified\\.json"))throw unavailable();
        if(nas==null||!nas.configured())throw new ApiException(503,"NAS_HISTORY_NOT_CONFIGURED","历史图片存储尚未配置或启用");
        NasArchiveStore.ArchiveSpec spec=new NasArchiveStore.ArchiveSpec(a.object(),a.project(),a.version(),a.bytes(),a.sha());
        NasArchiveStore.VerifiedRead opened=null;
        try{
            opened=nas.open(spec,a.manifestKey(),a.manifestSha());
            if(opened==null||opened.body()==null||opened.receipt()==null)throw new IOException();
            NasArchiveStore.ArchiveReceipt receipt=opened.receipt();
            if(!spec.equals(receipt.spec())||!a.objectKey().equals(receipt.objectKey())||!a.manifestKey().equals(receipt.manifestKey())||!a.manifestSha().equals(receipt.manifestSha256())||receipt.storageKind()!=NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT||!receipt.nasVerified()||!a.fingerprint().equals(receipt.mountFingerprint()))throw new IOException();
            NasArchiveStore.VerifiedRead owned=opened;
            InputStream guarded=new FilterInputStream(owned.body()){
                private boolean closed;
                @Override public int read()throws IOException{try{return in.read();}catch(IOException ex){closeQuietly(this);throw new IOException("FILE_HISTORY_READ_FAILED",null);}}
                @Override public int read(byte[] b,int o,int n)throws IOException{try{return in.read(b,o,n);}catch(IOException ex){closeQuietly(this);throw new IOException("FILE_HISTORY_READ_FAILED",null);}}
                @Override public void close()throws IOException{if(closed)return;closed=true;try{owned.close();}catch(IOException ex){throw new IOException("FILE_HISTORY_CLOSE_FAILED",null);}}
            };
            return new OpenContent(guarded,a.bytes());
        }catch(IOException|RuntimeException ex){closeQuietly(opened);throw unavailable();}
    }
    private OpenContent local(Source source,String variant,Archived archived){
        DirectoryStream<Path> directory=null;SeekableByteChannel channel=null;
        try{
            String key="original".equals(variant)?"original":variant+".jpg";Path path=local.path(source.file(),key);
            directory=Files.newDirectoryStream(path.getParent());
            if(!(directory instanceof SecureDirectoryStream<Path> secured))throw new IOException();
            BasicFileAttributes anchored=secured.getFileAttributeView(BasicFileAttributeView.class).readAttributes(),named=Files.readAttributes(path.getParent(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(anchored.fileKey()==null||!anchored.isDirectory()||!anchored.fileKey().equals(named.fileKey()))throw new IOException();
            BasicFileAttributes before=secured.getFileAttributeView(Path.of(key),BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();
            if(!before.isRegularFile()||before.fileKey()==null)throw new IOException();
            channel=secured.newByteChannel(Path.of(key),Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
            long bytes=channel.size(),expected="original".equals(variant)?source.bytes():archived==null?bytes:archived.bytes();
            if(bytes<1||bytes>FileService.MAX_BYTES||bytes!=expected)throw new IOException();
            String sha="original".equals(variant)?source.sha():archived==null?null:archived.sha();
            if(sha!=null){MessageDigest digest=FileStore.digest();ByteBuffer buffer=ByteBuffer.allocate(65536);long total=0;int count;while((count=channel.read(buffer))!=-1){if(count==0)continue;total+=count;if(total>expected)throw new IOException();buffer.flip();digest.update(buffer);buffer.clear();}if(total!=expected||!sha.equals(FileStore.hex(digest.digest())))throw new IOException();channel.position(0);}
            BasicFileAttributes after=secured.getFileAttributeView(Path.of(key),BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();
            if(!after.isRegularFile()||!before.fileKey().equals(after.fileKey())||after.size()!=bytes)throw new IOException();local.path(source.file(),key);
            DirectoryStream<Path> ownedDirectory=directory;SeekableByteChannel ownedChannel=channel;
            InputStream body=new FilterInputStream(Channels.newInputStream(channel)){
                private boolean closed;
                @Override public void close()throws IOException{if(closed)return;closed=true;IOException failure=null;try{ownedChannel.close();}catch(IOException ex){failure=ex;}try{ownedDirectory.close();}catch(IOException ex){failure=ex;}if(failure!=null)throw new IOException("FILE_STORAGE_CLOSE_FAILED",null);}
            };
            return new OpenContent(body,bytes);
        }catch(IOException|RuntimeException ex){closeQuietly(channel);closeQuietly(directory);throw unavailable();}
    }
    private static boolean uuid(String value){try{return value!=null&&UUID.fromString(value).toString().equals(value);}catch(IllegalArgumentException ex){return false;}}
    private static boolean hash(String value){return value!=null&&value.matches("[0-9a-f]{64}");}
    private static void closeQuietly(AutoCloseable value){if(value!=null)try{value.close();}catch(Exception ignored){}}
    private static ApiException unavailable(){return new ApiException(503,"FILE_HISTORY_UNAVAILABLE","图片存储暂时无法验证，请稍后重试");}
}
