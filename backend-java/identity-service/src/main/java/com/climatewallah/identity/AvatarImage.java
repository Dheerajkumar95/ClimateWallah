package com.climatewallah.identity;

import com.drew.imaging.ImageMetadataReader;
import com.drew.imaging.ImageProcessingException;
import com.drew.metadata.exif.ExifIFD0Directory;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import javax.imageio.ImageIO;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class AvatarImage {
    static final int LIMIT=2*1024*1024;

    private static boolean animated(byte[] data,String type) {
        if (type.equals("jpeg")) return false;
        boolean png=type.equals("png");
        var buffer=ByteBuffer.wrap(data);
        for (int at=png?8:12;at<=data.length-8;) {
            int size=png?buffer.getInt(at):Integer.reverseBytes(buffer.getInt(at+4));
            int tag=buffer.getInt(png?at+4:at);
            if (tag==0x6163544c || tag==0x414e494d || tag==0x414e4d46) return true;
            if (size<0 || size>data.length-at-8) return true;
            at+=size+(png?12:8+(size&1));
        }
        return false;
    }

    static byte[] clean(byte[] data) {
        if (data.length>LIMIT) throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(413));
        try (var input=ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers=ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException();
            var reader=readers.next();
            try {
                var type=reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!Set.of("png","jpeg","webp").contains(type) || animated(data,type)) throw new IOException();
                reader.setInput(input,false,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if (w<1 || h<1 || (long)w*h>16_000_000 || reader.getNumImages(true)!=1) throw new IOException();
                var exif=ImageMetadataReader.readMetadata(new ByteArrayInputStream(data)).getFirstDirectoryOfType(ExifIFD0Directory.class);
                Integer orientation=exif==null?null:exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
                int mode=orientation==null || orientation<1 || orientation>8?1:orientation;
                double scale=Math.min(1d,256d/Math.max(w,h));
                int width=Math.max(1,(int)Math.round(scale*w)),height=Math.max(1,(int)Math.round(scale*h));
                var small=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
                var g=small.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.drawImage(reader.read(0),0,0,width,height,null);
                } finally { g.dispose(); }
                var clean=new BufferedImage(mode>=5?height:width,mode>=5?width:height,BufferedImage.TYPE_INT_ARGB);
                for (int x=0;x<width;x++) for (int y=0;y<height;y++) {
                    int u=switch(mode) { case 2,3,7,8 -> width-1-x; default -> x; };
                    int v=switch(mode) { case 3,4,6,7 -> height-1-y; default -> y; };
                    clean.setRGB(mode>=5?v:u,mode>=5?u:v,small.getRGB(x,y));
                }
                var out=new ByteArrayOutputStream();
                if (!ImageIO.write(clean,"png",out)) throw new IOException();
                return out.toByteArray();
            } finally { reader.dispose(); }
        } catch (IOException | ImageProcessingException | RuntimeException bad) {
            throw new ResponseStatusException(BAD_REQUEST,"Unsupported or invalid profile image");
        }
    }
}
