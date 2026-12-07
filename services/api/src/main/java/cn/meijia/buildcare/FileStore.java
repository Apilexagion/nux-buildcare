package cn.meijia.buildcare;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 只接受服务生成的键；运行于Linux持久卷，禁止路径/祖先链接及多硬链原件。 */
@Component
public class FileStore {
    private final Path root;
    public FileStore(FileSettings settings) { root=settings.root(); }
    static MessageDigest digest() { try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);} }
    static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }
    static void identifier(String id) { if(id==null||!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new ApiException(400,"FILE_ID_INVALID","文件标识无效"); }
    private void ancestors(Path path) throws IOException {
        Path cursor=path.getRoot();
        for(Path segment:path){cursor=cursor.resolve(segment);if(!Files.exists(cursor,LinkOption.NOFOLLOW_LINKS))break;
            BasicFileAttributes a=Files.readAttributes(cursor,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(a.isSymbolicLink()||a.isOther()||!cursor.toRealPath().equals(cursor.toAbsolutePath().normalize()))throw new IOException("FILE_LINK_REJECTED");
        }
    }
    Path directory(String id) throws IOException { identifier(id); Path path=root.resolve(id); ancestors(path); Files.createDirectories(path); ancestors(path); return path; }
    Path path(String id,String name) throws IOException {
        if(!name.matches("(?:original|thumbnail\\.jpg|preview\\.jpg|part-[0-9]{1,2}|pending-[0-9a-f-]{36})"))throw new IOException("FILE_KEY_INVALID");
        Path p=directory(id).resolve(name);ancestors(p);
        if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)){
            if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))throw new IOException("FILE_NOT_REGULAR");
            try { if(((Number)Files.getAttribute(p,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1)throw new IOException("FILE_HARDLINK_REJECTED"); }
            catch(UnsupportedOperationException ex){throw new IOException("FILE_STORAGE_REQUIRES_LINK_SAFE_FILESYSTEM");}
        }
        return p;
    }
    record Received(Path path,long bytes,String sha256) {}
    Received receive(String id,InputStream input,long expected,String expectedHash) throws IOException {
        Path temp=path(id,"pending-"+UUID.randomUUID());MessageDigest hash=digest();long total=0;
        try(FileChannel channel=FileChannel.open(temp,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            OutputStream out=Channels.newOutputStream(channel);byte[] b=new byte[65536];int n;
            while((n=input.read(b))!=-1){total+=n;if(total>expected)throw new ApiException(400,"PART_SIZE_MISMATCH","分片大小不符");hash.update(b,0,n);out.write(b,0,n);}channel.force(true);
        } catch(IOException|RuntimeException ex){Files.deleteIfExists(temp);throw ex;}
        String actual=hex(hash.digest());
        if(total!=expected||!actual.equals(expectedHash)){Files.deleteIfExists(temp);throw new ApiException(409,"PART_DIGEST_MISMATCH","分片大小或摘要不符，请重传该分片");}
        return new Received(temp,total,actual);
    }
    void commitPart(String id,int index,Received received) throws IOException {
        Path dest=path(id,"part-"+index);
        if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS)){
            if(Files.size(dest)!=received.bytes()||!sha256(dest).equals(received.sha256()))throw new ApiException(409,"PART_CONFLICT","同一分片已收到不同内容");
            Files.deleteIfExists(received.path());return;
        }
        Files.move(received.path(),dest,StandardCopyOption.ATOMIC_MOVE);sync(directory(id));
    }
    Path assemble(String id,int count,long bytes,String sha) throws IOException {
        Path original=path(id,"original");
        if(Files.exists(original,LinkOption.NOFOLLOW_LINKS)){if(Files.size(original)!=bytes||!sha256(original).equals(sha))throw new ApiException(409,"FILE_DIGEST_MISMATCH","原件校验不符");return original;}
        Path temp=path(id,"pending-"+UUID.randomUUID());MessageDigest digest=digest();long total=0;
        try(FileChannel output=FileChannel.open(temp,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            OutputStream out=Channels.newOutputStream(output);byte[] b=new byte[65536];
            for(int i=1;i<=count;i++){Path part=path(id,"part-"+i);try(InputStream in=Files.newInputStream(part,LinkOption.NOFOLLOW_LINKS)){int n;while((n=in.read(b))!=-1){total+=n;if(total>bytes)throw new IOException("FILE_SIZE_MISMATCH");digest.update(b,0,n);out.write(b,0,n);}}}output.force(true);
        }catch(IOException|RuntimeException ex){Files.deleteIfExists(temp);throw ex;}
        if(total!=bytes||!hex(digest.digest()).equals(sha)){Files.deleteIfExists(temp);throw new ApiException(409,"FILE_DIGEST_MISMATCH","整图大小或摘要不符，请核对原图");}
        Files.move(temp,original,StandardCopyOption.ATOMIC_MOVE);sync(directory(id));return original;
    }
    static void sync(Path directory) throws IOException { try(FileChannel channel=FileChannel.open(directory,StandardOpenOption.READ)){channel.force(true);} }
    static String sha256(Path path) throws IOException { MessageDigest d=digest();try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest()); }
    void discard(Received received) { try{Files.deleteIfExists(received.path());}catch(IOException ignored){/* 未提交临时片保留，绝不删除已完成原件。 */} }
}
