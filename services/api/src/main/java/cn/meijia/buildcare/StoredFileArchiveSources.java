package cn.meijia.buildcare;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 真实微盘原件及服务端固定派生图适配；由独立worker显式组装，默认不启用。 */
public final class StoredFileArchiveSources implements FileArchiveSources {
    private final FileStore files;private final WeDriveGateway gateway;
    public StoredFileArchiveSources(FileStore files,WeDriveGateway gateway){this.files=Objects.requireNonNull(files);this.gateway=Objects.requireNonNull(gateway);}
    @Override public List<Derivative> derivatives(String fileId)throws IOException{
        outsideTransaction();FileStore.identifier(fileId);List<Derivative> result=new ArrayList<>();
        for(String variant:List.of("THUMBNAIL","PREVIEW")){
            Path path=files.path(fileId,name(variant));if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))continue;
            try(FileChannel channel=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
                long expected=channel.size();if(expected<1||expected>FileService.MAX_BYTES)throw new IOException("ARCHIVE_SOURCE_SPEC_INVALID");
                MessageDigest digest=FileStore.digest();InputStream input=Channels.newInputStream(channel);byte[] buffer=new byte[65536];long total=0;int count;
                while((count=input.read(buffer))!=-1){total+=count;if(total>expected)throw new IOException("ARCHIVE_SOURCE_SPEC_CHANGED");digest.update(buffer,0,count);}
                if(total!=expected||channel.size()!=expected)throw new IOException("ARCHIVE_SOURCE_SPEC_CHANGED");result.add(new Derivative(variant,total,FileStore.hex(digest.digest())));
            }
        }return List.copyOf(result);
    }
    @Override public <T>T read(FileArchiveCoordinator.ArchiveObject object,WeDriveGateway.DownloadReader<T> reader)throws IOException{
        outsideTransaction();if("ORIGINAL".equals(object.variant()))return gateway.download(object.remoteId(),object.bytes(),object.sha256(),reader);
        Path path=files.path(object.fileId(),name(object.variant()));try(InputStream input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){return reader.read(input);}
    }
    private static String name(String variant){return switch(variant){case "THUMBNAIL"->"thumbnail.jpg";case "PREVIEW"->"preview.jpg";default->throw new IllegalArgumentException("ARCHIVE_VARIANT_INVALID");};}
    private static void outsideTransaction(){if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("归档源IO不能位于数据库事务中");}
}
