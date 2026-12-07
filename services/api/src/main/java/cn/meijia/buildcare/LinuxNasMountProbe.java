package cn.meijia.buildcare;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 只接受当前Linux网络挂载精确证据，不以目录存在或UNC外观判NAS在线。 */
public final class LinuxNasMountProbe implements NasArchiveStore.MountProbe {
    record Mount(String id,String device,Path point,String fs,String source) {}
    private static final Set<String> TYPES=Set.of("nfs","nfs4","cifs","smb3");
    private final Path expectedMount;private final String expectedSource,expectedFs,identity;
    public LinuxNasMountProbe(Path expectedMount,String expectedSource,String expectedFs,UUID identity){
        if(expectedMount==null||!expectedMount.isAbsolute()||!expectedMount.equals(expectedMount.normalize())||expectedSource==null||expectedSource.isBlank()||!TYPES.contains(expectedFs)||identity==null)throw new IllegalArgumentException("NAS_MOUNT_CONFIG_INVALID");
        this.expectedMount=expectedMount;this.expectedSource=expectedSource;this.expectedFs=expectedFs;this.identity=identity.toString();
    }
    @Override public NasArchiveStore.MountProof online(Path root,boolean write)throws IOException{
        try{
            if(!System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("linux"))throw NasArchiveStore.failure("NAS_PLATFORM_UNSUPPORTED");
            NasArchiveStore.safeAncestors(root);String mounts=Files.readString(Path.of("/proc/self/mountinfo"),StandardCharsets.UTF_8);Mount mount=select(mounts,root);
            if(mount==null||!mount.point().equals(expectedMount)||!mount.source().equals(expectedSource)||!mount.fs().equals(expectedFs)||!TYPES.contains(mount.fs()))throw NasArchiveStore.failure("NAS_NETWORK_MOUNT_UNVERIFIED");
            java.nio.file.FileStore actual=Files.getFileStore(root);if(!actual.type().equals(mount.fs())||write&&actual.isReadOnly())throw NasArchiveStore.failure("NAS_NETWORK_MOUNT_UNVERIFIED");
            String fingerprint=NasArchiveStore.sha256((mount.id()+"\n"+mount.device()+"\n"+mount.point()+"\n"+mount.fs()+"\n"+mount.source()+"\n"+identity).getBytes(StandardCharsets.UTF_8));
            return new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT,identity,fingerprint);
        }catch(IOException|RuntimeException ex){throw NasArchiveStore.failure(ex instanceof NasArchiveStore.ArchiveFailure safe?safe.code():"NAS_MOUNT_UNAVAILABLE");}
    }
    static Mount select(String data,Path root)throws IOException{
        Mount selected=null;
        for(String line:data.split("\n")){String[] halves=line.split(" - ",2);if(halves.length!=2)continue;String[] left=halves[0].split(" "),right=halves[1].split(" ");if(left.length<6||right.length<2)continue;
            try{Path point=Path.of(unescape(left[4]));if(!point.isAbsolute()||!point.equals(point.normalize()))continue;Mount mount=new Mount(left[0],left[2],point,right[0],unescape(right[1]));if(root.startsWith(point)&&(selected==null||point.getNameCount()>selected.point().getNameCount()))selected=mount;}
            catch(IllegalArgumentException ex){throw NasArchiveStore.failure("NAS_MOUNTINFO_INVALID");}
        }return selected;
    }
    private static String unescape(String value){StringBuilder out=new StringBuilder();for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c=='\\'){if(i+3>=value.length()||!value.substring(i+1,i+4).matches("[0-7]{3}"))throw new IllegalArgumentException();out.append((char)Integer.parseInt(value.substring(i+1,i+4),8));i+=3;}else out.append(c);}return out.toString();}
    @Override public String toString(){return "LinuxNasMountProbe[redacted]";}
}
