package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class FileImagesTest {
    @TempDir Path directory;
    @Test void actualJpegPngAndWebpDecodeAndMismatchFails()throws Exception{
        FileSettings settings=FileStoreTest.settings(directory);FileImages images=new FileImages(settings,new FileStore(settings));
        for(String format:new String[]{"jpeg","png"}){Path p=directory.resolve("image."+format);assertTrue(ImageIO.write(new BufferedImage(4,3,BufferedImage.TYPE_INT_RGB),format,p.toFile()));images.inspect(p,"image/"+format);assertThrows(ApiException.class,()->images.inspect(p,"image/webp"));}
        Path webp=directory.resolve("actual.webp");try(InputStream input=getClass().getResourceAsStream("/files/test.webp")){assertNotNull(input);Files.copy(input,webp);}images.inspect(webp,"image/webp");assertEquals(4,ImageIO.read(webp.toFile()).getWidth());
    }
    @Test void arbitraryBytesAndTruncatedImagesFailClosed()throws Exception{
        FileSettings settings=FileStoreTest.settings(directory);FileImages images=new FileImages(settings,new FileStore(settings));Path p=directory.resolve("bad");Files.writeString(p,"not an image");assertThrows(ApiException.class,()->images.inspect(p,"image/jpeg"));ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(20,20,BufferedImage.TYPE_INT_RGB),"jpeg",out);Files.write(p,java.util.Arrays.copyOf(out.toByteArray(),out.size()/2));assertThrows(Exception.class,()->images.inspect(p,"image/jpeg"));
    }
    @Test void pixelBudgetCheckedBeforeFullDecodeAndDerivativesBounded()throws Exception{
        FileSettings settings=new FileSettings(new MockEnvironment().withProperty("FILES_STORAGE_ROOT",directory.toString()).withProperty("FILES_MAX_PIXELS","1000000"),OAuthStateStoreTest.settings());FileStore store=new FileStore(settings);FileImages images=new FileImages(settings,store);String id=UUID.randomUUID().toString();Path p=store.path(id,"original");ImageIO.write(new BufferedImage(2000,1000,BufferedImage.TYPE_INT_RGB),"png",p.toFile());assertEquals(413,assertThrows(ApiException.class,()->images.inspect(p,"image/png")).status());
        ImageIO.write(new BufferedImage(1000,600,BufferedImage.TYPE_INT_RGB),"png",p.toFile());images.derivatives(id,"image/png");BufferedImage thumb=ImageIO.read(store.path(id,"thumbnail.jpg").toFile()),preview=ImageIO.read(store.path(id,"preview.jpg").toFile());assertEquals(480,thumb.getWidth());assertEquals(288,thumb.getHeight());assertEquals(1000,preview.getWidth());assertTrue(Files.size(p)>0);
    }
    @Test void exifRotationPreservesCorrectDimensionsAndPixelOrientation()throws Exception{
        BufferedImage image=new BufferedImage(2,3,BufferedImage.TYPE_INT_RGB);image.setRGB(0,0,0xff0000);BufferedImage turned=FileImages.orient(image,6);assertEquals(3,turned.getWidth());assertEquals(2,turned.getHeight());assertEquals(0xff0000,turned.getRGB(2,0)&0xffffff);
        Path jpeg=directory.resolve("orientation.jpg");ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(3,2,BufferedImage.TYPE_INT_RGB),"jpeg",out);byte[] source=out.toByteArray(),exif={69,120,105,102,0,0,73,73,42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0};try(OutputStream file=Files.newOutputStream(jpeg)){file.write(source,0,2);file.write(new byte[]{(byte)255,(byte)225,0,34});file.write(exif);file.write(source,2,source.length-2);}assertEquals(6,FileImages.jpegOrientation(jpeg));
    }
}
