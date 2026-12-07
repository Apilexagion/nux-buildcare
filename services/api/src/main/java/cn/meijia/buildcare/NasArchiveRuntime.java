package cn.meijia.buildcare;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Clock;
import java.util.*;

/** worker/history显式共用；关闭时完全不触碰路径，启用时不创建或修改NAS布局。 */
public final class NasArchiveRuntime {
    private NasArchiveRuntime() {}
    public static Optional<NasArchiveStore> openStore(ArchiveWorkerSettings settings,Clock clock)throws IOException {
        return openStore(settings,clock,true);
    }
    public static Optional<NasArchiveStore> openStore(ArchiveWorkerSettings settings,Clock clock,boolean writable)throws IOException {
        if(!settings.enabled())return Optional.empty();
        var probe=new LinuxNasMountProbe(settings.mount(),settings.source(),settings.fs(),settings.identity());
        verifyLayout(settings,probe,writable);return Optional.of(new NasArchiveStore(settings.root(),probe,clock));
    }
    static void verifyLayout(ArchiveWorkerSettings settings,NasArchiveStore.MountProbe probe)throws IOException { verifyLayout(settings,probe,true); }
    static void verifyLayout(ArchiveWorkerSettings settings,NasArchiveStore.MountProbe probe,boolean writable)throws IOException {
        try {
            NasArchiveStore.safeAncestors(settings.root());
            var proof=probe.online(settings.root(),writable);
            if(!proof.nasVerified()||!settings.identity().toString().equals(proof.identity()))throw new IOException();
            try(DirectoryStream<Path> directory=Files.newDirectoryStream(settings.root())) {
                if(!(directory instanceof SecureDirectoryStream<Path> secure))throw new IOException();
                safeDirectory(secure.getFileAttributeView(PosixFileAttributeView.class).readAttributes());
                Path marker=Path.of(".buildcare-nas-id");
                PosixFileAttributes attrs=secure.getFileAttributeView(marker,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();
                if(!attrs.isRegularFile()||attrs.isSymbolicLink()||writableByOthers(attrs)||attrs.size()>128)throw new IOException();
                byte[] expected=("buildcare-nas-v1\n"+settings.identity()+"\n").getBytes(StandardCharsets.UTF_8);
                try(SeekableByteChannel channel=secure.newByteChannel(marker,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS))) {
                    if(channel.size()!=expected.length)throw new IOException();ByteBuffer bytes=ByteBuffer.allocate(expected.length+1);
                    while(bytes.hasRemaining()&&channel.read(bytes)!=-1){}
                    if(bytes.position()!=expected.length||!Arrays.equals(expected,Arrays.copyOf(bytes.array(),bytes.position())))throw new IOException();
                }
                for(int n=0;n<256;n++)try(SecureDirectoryStream<Path> shard=secure.newDirectoryStream(Path.of(String.format(Locale.ROOT,"%02x",n)),LinkOption.NOFOLLOW_LINKS)) {
                    safeDirectory(shard.getFileAttributeView(PosixFileAttributeView.class).readAttributes());
                }
            }
            if(!probe.online(settings.root(),writable).equals(proof))throw new IOException();
        }catch(IOException|RuntimeException ex){throw new IOException("ARCHIVE_NAS_LAYOUT_UNVERIFIED",null);}
    }
    private static void safeDirectory(PosixFileAttributes attrs)throws IOException{if(!attrs.isDirectory()||attrs.isSymbolicLink()||writableByOthers(attrs))throw new IOException();}
    private static boolean writableByOthers(PosixFileAttributes attrs){return attrs.permissions().contains(PosixFilePermission.GROUP_WRITE)||attrs.permissions().contains(PosixFilePermission.OTHERS_WRITE);}
}
