package com.climatewallah.platform.web;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.exif.ExifIFD0Directory;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** One page of an attachment as a picture for the browser. Used by project files, room attachments and energy files. */
public final class PagePreview {
    private static final int SIDE=1400;
    private static final long PIXELS=24_000_000;

    private PagePreview() {}

    public static Document render(byte[] data,String name,int page) {
        try {
            int pages=1;
            BufferedImage image;
            if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                try (var pdf=Loader.loadPDF(data)) {
                    pages=pdf.getNumberOfPages();
                    if (page<1 || page>pages) throw new IOException();
                    var box=pdf.getPage(page-1).getCropBox();
                    float side=Math.max(box.getWidth(),box.getHeight());
                    if (!Float.isFinite(side) || side<=0) throw new IOException();
                    var renderer=new PDFRenderer(pdf);
                    renderer.setSubsamplingAllowed(true);
                    image=renderer.renderImage(page-1,Math.min(3f,SIDE/side));
                }
            } else {
                if (page!=1) throw new IOException();
                image=picture(data,SIDE);
            }
            var out=new ByteArrayOutputStream();
            if (!ImageIO.write(image,"png",out)) throw new IOException();
            return new Document("pages",pages).append("image",Base64.getEncoder().encodeToString(out.toByteArray()));
        } catch (IOException | RuntimeException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Preview unavailable. Choose a valid PDF, JPEG, PNG or WebP image.");
        }
    }

    /** The upright picture, reduced so that no side is longer than the given number of pixels. */
    static BufferedImage picture(byte[] data,int side) throws IOException {
        try (var input=ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers=ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException();
            var reader=readers.next();
            try {
                if (!Set.of("jpeg","png","webp").contains(reader.getFormatName().toLowerCase(Locale.ROOT))) throw new IOException();
                reader.setInput(input,false,false);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if (w<1 || h<1 || (long)w*h>PIXELS) throw new IOException();
                var raw=reader.read(0);
                double scale=Math.min(1,(double)side/Math.max(w,h));
                return upright(raw,Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)),orientation(data));
            } finally { reader.dispose(); }
        }
    }

    /** Phone cameras store the picture as the sensor saw it and note how to turn it. */
    private static int orientation(byte[] data) {
        try {
            var exif=ImageMetadataReader.readMetadata(new ByteArrayInputStream(data)).getFirstDirectoryOfType(ExifIFD0Directory.class);
            Integer value=exif==null?null:exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
            return value==null || value<1 || value>8?1:value;
        } catch (Exception unreadable) { return 1; }
    }

    private static BufferedImage upright(BufferedImage raw,int width,int height,int mode) {
        boolean turned=mode>=5;
        var image=new BufferedImage(turned?height:width,turned?width:height,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.transform(switch (mode) {
                case 2 -> new java.awt.geom.AffineTransform(-1,0,0,1,width,0);
                case 3 -> new java.awt.geom.AffineTransform(-1,0,0,-1,width,height);
                case 4 -> new java.awt.geom.AffineTransform(1,0,0,-1,0,height);
                case 5 -> new java.awt.geom.AffineTransform(0,1,1,0,0,0);
                case 6 -> new java.awt.geom.AffineTransform(0,1,-1,0,height,0);
                case 7 -> new java.awt.geom.AffineTransform(0,-1,-1,0,height,width);
                case 8 -> new java.awt.geom.AffineTransform(0,-1,1,0,0,width);
                default -> new java.awt.geom.AffineTransform();
            });
            g.drawImage(raw,0,0,width,height,null);
        } finally { g.dispose(); }
        return image;
    }
}
