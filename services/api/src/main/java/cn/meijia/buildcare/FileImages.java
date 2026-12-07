package cn.meijia.buildcare;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.geom.AffineTransform;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import org.springframework.stereotype.Component;

@Component
final class FileImages {
    private final FileSettings settings;private final FileStore store;
    FileImages(FileSettings settings,FileStore store){this.settings=settings;this.store=store;}
    private BufferedImage read(Path path,String expected) throws IOException {
        try(FileImageInputStream stream=new FileImageInputStream(path.toFile())){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);if(!readers.hasNext())throw invalid();ImageReader reader=readers.next();
            try{AtomicBoolean warning=new AtomicBoolean();reader.addIIOReadWarningListener((source,message)->warning.set(true));reader.setInput(stream,true,true);String format=reader.getFormatName().toLowerCase(Locale.ROOT);String actual=switch(format){case "jpeg","jpg"->"image/jpeg";case "png"->"image/png";case "webp"->"image/webp";default->"";};
                if(!expected.equals(actual))throw invalid();int w=reader.getWidth(0),h=reader.getHeight(0);if(w<1||h<1||w>20000||h>20000||(long)w*h>settings.maxPixels())throw new ApiException(413,"IMAGE_PIXELS_EXCEEDED","图片像素过大，请选择较小原图");
                BufferedImage image=reader.read(0);if(image==null||image.getWidth()!=w||image.getHeight()!=h||warning.get())throw invalid();return image;
            }finally{reader.dispose();}
        }catch(javax.imageio.IIOException ex){throw invalid();}
    }
    void inspect(Path path,String expected) throws IOException { BufferedImage image=read(path,expected);image.flush(); }
    void derivatives(String fileId,String media) throws IOException {
        Path original=store.path(fileId,"original");BufferedImage image=read(original,media);if("image/jpeg".equals(media))image=orient(image,jpegOrientation(original));
        try{write(fileId,"thumbnail.jpg",image,480);write(fileId,"preview.jpg",image,1600);}finally{image.flush();}
    }
    /** 只读有界JPEG APP1，不保留EXIF/GPS；原件不改，衍生图按相机方向显示。 */
    static int jpegOrientation(Path path)throws IOException{
        try(DataInputStream in=new DataInputStream(Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS))){
            if(in.readUnsignedShort()!=0xffd8)return 1;int scanned=2;
            while(scanned<262144){int prefix=in.read();if(prefix!=255)return 1;int marker;do{marker=in.read();}while(marker==255);if(marker<0||marker==0xda||marker==0xd9)return 1;
                if(marker==1||(marker>=0xd0&&marker<=0xd8))continue;int length=in.readUnsignedShort()-2;if(length<0)return 1;scanned+=length+4;if(scanned>262144)return 1;byte[] payload=in.readNBytes(length);if(payload.length!=length)return 1;
                if(marker==0xe1&&length>=14&&payload[0]=='E'&&payload[1]=='x'&&payload[2]=='i'&&payload[3]=='f'&&payload[4]==0&&payload[5]==0){
                    ByteBuffer t=ByteBuffer.wrap(payload,6,length-6).slice();if(t.get(0)=='I'&&t.get(1)=='I')t.order(ByteOrder.LITTLE_ENDIAN);else if(t.get(0)=='M'&&t.get(1)=='M')t.order(ByteOrder.BIG_ENDIAN);else return 1;
                    if(Short.toUnsignedInt(t.getShort(2))!=42)return 1;long offset=Integer.toUnsignedLong(t.getInt(4));if(offset>t.limit()-2)return 1;int at=(int)offset,entries=Short.toUnsignedInt(t.getShort(at));
                    for(int i=0;i<entries;i++){long item=(long)at+2+12L*i;if(item>t.limit()-12)return 1;int p=(int)item;if(Short.toUnsignedInt(t.getShort(p))==0x0112&&Short.toUnsignedInt(t.getShort(p+2))==3&&t.getInt(p+4)==1){int value=Short.toUnsignedInt(t.getShort(p+8));return value>=1&&value<=8?value:1;}}
                }
            }return 1;
        }catch(java.io.EOFException ex){return 1;}
    }
    static BufferedImage orient(BufferedImage image,int orientation){
        if(orientation<2||orientation>8)return image;int w=image.getWidth(),h=image.getHeight();boolean swap=orientation>=5;
        BufferedImage result=new BufferedImage(swap?h:w,swap?w:h,BufferedImage.TYPE_INT_RGB);AffineTransform t=switch(orientation){case 2->new AffineTransform(-1,0,0,1,w,0);case 3->new AffineTransform(-1,0,0,-1,w,h);case 4->new AffineTransform(1,0,0,-1,0,h);case 5->new AffineTransform(0,1,1,0,0,0);case 6->new AffineTransform(0,1,-1,0,h,0);case 7->new AffineTransform(0,-1,-1,0,h,w);default->new AffineTransform(0,-1,1,0,0,w);};
        Graphics2D graphics=result.createGraphics();graphics.drawImage(image,t,null);graphics.dispose();image.flush();return result;
    }
    private void write(String id,String name,BufferedImage source,int bound)throws IOException{
        double scale=Math.min(1,(double)bound/Math.max(source.getWidth(),source.getHeight()));int w=Math.max(1,(int)Math.round(source.getWidth()*scale)),h=Math.max(1,(int)Math.round(source.getHeight()*scale));
        BufferedImage target=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);Graphics2D g=target.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,w,h);g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);g.drawImage(source,0,0,w,h,null);g.dispose();
        Path temp=store.path(id,"pending-"+UUID.randomUUID()),dest=store.path(id,name);
        try(FileChannel channel=FileChannel.open(temp,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            OutputStream output=Channels.newOutputStream(channel);if(!ImageIO.write(target,"jpeg",output))throw new IOException("IMAGE_ENCODER_UNAVAILABLE");channel.force(true);
        }finally{target.flush();}
        Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);FileStore.sync(store.directory(id));
    }
    private ApiException invalid(){return new ApiException(415,"IMAGE_FORMAT_UNSUPPORTED","图片内容不完整、与声明类型不符或当前未支持解码；请使用JPEG/PNG，WebP须有可用解码器");}
}
