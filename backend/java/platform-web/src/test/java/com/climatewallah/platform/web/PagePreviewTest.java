package com.climatewallah.platform.web;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class PagePreviewTest {
    private static BufferedImage picture(byte[] data,String name) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(PagePreview.render(data,name,1).getString("image"))));
    }

    /** 80 x 40 with a red left half and a blue right half, and the given camera orientation. */
    private static byte[] photo(int orientation) throws IOException {
        var image=new BufferedImage(80,40,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0,0,40,40);
        g.setColor(Color.BLUE);
        g.fillRect(40,0,40,40);
        g.dispose();
        var out=new ByteArrayOutputStream();
        ImageIO.write(image,"jpg",out);
        byte[] plain=out.toByteArray();
        var exif=new byte[]{(byte)0xFF,(byte)0xE1,0,34,'E','x','i','f',0,0,'M','M',0,42,0,0,0,8,0,1,1,18,0,3,0,0,0,1,0,(byte)orientation,0,0,0,0,0,0};
        var tagged=new ByteArrayOutputStream();
        tagged.write(plain,0,2);
        tagged.write(exif);
        tagged.write(plain,2,plain.length-2);
        return tagged.toByteArray();
    }

    private static boolean red(BufferedImage image,int x,int y) {
        var color=new Color(image.getRGB(x,y));
        return color.getRed()>150 && color.getBlue()<100;
    }

    @Test void phonePicturesStandUpright() throws Exception {
        for (int mode=1;mode<=8;mode++) {
            var image=picture(photo(mode),"Site.JPG");
            assertEquals(mode<5?80:40,image.getWidth(),"mode "+mode);
            assertEquals(mode<5?40:80,image.getHeight(),"mode "+mode);
            boolean first=mode<5?red(image,8,20):red(image,20,8);
            assertEquals(mode==1 || mode==4 || mode==5 || mode==6,first,"mode "+mode);
        }
    }

    @Test void largePicturesAreReducedToTheReadingSize() throws Exception {
        var out=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3000,1500,BufferedImage.TYPE_INT_ARGB),"png",out);
        var image=picture(out.toByteArray(),"plan.png");
        assertEquals(1400,image.getWidth());
        assertEquals(700,image.getHeight());
    }

    @Test void webpAndRestrictedPdfAreShown() throws Exception {
        byte[] webp=Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==");
        assertEquals(1,picture(webp,"tile.webp").getWidth());
        for (String owner:new String[]{"","owner"}) for (String reader:new String[]{"","reader"}) {
            var out=new ByteArrayOutputStream();
            try (var pdf=new PDDocument()) {
                pdf.addPage(new PDPage());
                var rules=new StandardProtectionPolicy(owner,reader,new AccessPermission());
                rules.setEncryptionKeyLength(256);
                rules.setPreferAES(true);
                if (!owner.isEmpty()) pdf.protect(rules);
                pdf.save(out);
            }
            if (owner.isEmpty() || reader.isEmpty()) assertEquals(1,PagePreview.render(out.toByteArray(),"Guideline.PDF",1).get("pages"));
            else assertEquals(422,assertThrows(ResponseStatusException.class,() -> PagePreview.render(out.toByteArray(),"Guideline.PDF",1)).getStatusCode().value());
        }
    }

    @Test void damagedFilesAndMissingPagesAreRefused() throws Exception {
        for (Object[] row:new Object[][]{{photo(1),"a.jpg",2},{photo(1),"a.pdf",1},{new byte[0],"a.png",1},{"text".getBytes(),"notes.csv",1}}) {
            var failure=assertThrows(ResponseStatusException.class,() -> PagePreview.render((byte[])row[0],(String)row[1],(int)row[2]));
            assertEquals(422,failure.getStatusCode().value());
            assertEquals("Preview unavailable. Choose a valid PDF, JPEG, PNG or WebP image.",failure.getReason());
        }
    }
}
