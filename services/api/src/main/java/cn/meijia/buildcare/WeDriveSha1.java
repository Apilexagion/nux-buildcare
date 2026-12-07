package cn.meijia.buildcare;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** 官方分块协议：中间块为累积压缩state的小端字节，最后块为完整SHA1。非安全签名用途。 */
final class WeDriveSha1 {
    static final int BLOCK=2097152;
    record Manifest(long bytes,String sha256,List<String> blocks) {}
    static Manifest manifest(Path path) throws IOException {
        MessageDigest sha1;try{sha1=MessageDigest.getInstance("SHA-1");}catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
        MessageDigest sha256=FileStore.digest();long size=Files.size(path),position=0;List<String> blocks=new ArrayList<>();
        if(size<1||size>52428800)throw new IOException("FILE_SIZE_INVALID");
        int[] state={0x67452301,0xefcdab89,0x98badcfe,0x10325476,0xc3d2e1f0};
        try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
            while(position<size){byte[] block=in.readNBytes((int)Math.min(BLOCK,size-position));if(block.length!=Math.min(BLOCK,size-position))throw new IOException("FILE_CHANGED");
                sha1.update(block);sha256.update(block);position+=block.length;
                if(position==size)blocks.add(HexFormat.of().formatHex(sha1.digest()));
                else { update(state,block);ByteBuffer b=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);for(int x:state)b.putInt(x);blocks.add(HexFormat.of().formatHex(b.array())); }
            }
            if(in.read()!=-1)throw new IOException("FILE_CHANGED");
        }
        return new Manifest(size,FileStore.hex(sha256.digest()),List.copyOf(blocks));
    }
    private static void update(int[] state,byte[] input) {
        if(input.length%64!=0)throw new IllegalArgumentException("SHA1_ALIGNMENT");int[] w=new int[80];
        for(int offset=0;offset<input.length;offset+=64){
            for(int i=0;i<16;i++){int at=offset+i*4;w[i]=(input[at]&255)<<24|(input[at+1]&255)<<16|(input[at+2]&255)<<8|input[at+3]&255;}
            for(int i=16;i<80;i++)w[i]=Integer.rotateLeft(w[i-3]^w[i-8]^w[i-14]^w[i-16],1);
            int a=state[0],b=state[1],c=state[2],d=state[3],e=state[4];
            for(int i=0;i<80;i++){int f,k;if(i<20){f=(b&c)|(~b&d);k=0x5a827999;}else if(i<40){f=b^c^d;k=0x6ed9eba1;}else if(i<60){f=(b&c)|(b&d)|(c&d);k=0x8f1bbcdc;}else{f=b^c^d;k=0xca62c1d6;}
                int next=Integer.rotateLeft(a,5)+f+e+k+w[i];e=d;d=c;c=Integer.rotateLeft(b,30);b=a;a=next;}
            state[0]+=a;state[1]+=b;state[2]+=c;state[3]+=d;state[4]+=e;
        }
    }
}
