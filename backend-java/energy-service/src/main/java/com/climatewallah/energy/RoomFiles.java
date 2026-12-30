package com.climatewallah.energy;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("energy-preview")
final class RoomFiles {
    private final GridFSBucket bucket;
    static final int MAX=10*1024*1024;

    RoomFiles(MongoDatabase db) { bucket=GridFSBuckets.create(db,"energy_files"); }

    static Document render(byte[] data,String name,int page) {
        if (page<1) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        try {
            BufferedImage image;
            int count=1;
            if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                try (var pdf=Loader.loadPDF(data)) {
                    count=pdf.getNumberOfPages();
                    if (page>count || pdf.isEncrypted()) throw new IOException();
                    var rect=pdf.getPage(page-1).getCropBox();
                    float side=Math.max(rect.getWidth(),rect.getHeight());
                    if (!Float.isFinite(side) || side<=0) throw new IOException();
                    var renderer=new PDFRenderer(pdf);
                    renderer.setSubsamplingAllowed(true);
                    image=renderer.renderImage(page-1,Math.min(3f,1400f/side));
                }
            } else {
                if (page!=1) throw new IOException();
                try (var input=ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
                    var readers=ImageIO.getImageReaders(input);
                    if (!readers.hasNext()) throw new IOException();
                    var reader=readers.next();
                    try {
                        reader.setInput(input);
                        int w=reader.getWidth(0),h=reader.getHeight(0);
                        if ((long)w*h>24000000 || !Set.of("jpeg","png","webp").contains(reader.getFormatName().toLowerCase(Locale.ROOT)))
                            throw new IOException();
                        var raw=reader.read(0);
                        double scale=Math.min(1,1400d/Math.max(w,h));
                        image=new BufferedImage(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),BufferedImage.TYPE_INT_RGB);
                        var g=image.createGraphics();
                        try { g.drawImage(raw,0,0,image.getWidth(),image.getHeight(),null); }
                        finally { g.dispose(); }
                    } finally { reader.dispose(); }
                }
            }
            var out=new ByteArrayOutputStream();
            ImageIO.write(image,"png",out);
            return new Document("pages",count).append("image",Base64.getEncoder().encodeToString(out.toByteArray()));
        } catch (IOException | RuntimeException error) { throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }
    }

    void upload(Document row,MultipartFile file) throws IOException {
        String name=Objects.toString(file.getOriginalFilename(),"").replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1);
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        if (file.isEmpty() || file.getSize()>MAX || name.length()>180 || name.chars().anyMatch(Character::isISOControl)
                || !name.contains(".") || !Set.of("pdf","jpg","jpeg","png","webp","docx","xlsx","csv").contains(ext))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        byte[] data=file.getBytes();
        if (!Set.of("docx","xlsx","csv").contains(ext)) render(data,name,1);
        var metadata=new Document("audit_id",row.get("audit_id")).append("kind","message");
        if (row.containsKey("is_demo")) metadata.append("is_demo",true).append("demo_batch_id",row.get("demo_batch_id"));
        var fid=bucket.uploadFromStream(row.getString("id"),new ByteArrayInputStream(data),new GridFSUploadOptions().metadata(metadata));
        row.append("filename",name).append("file_id",fid.toHexString());
    }

    void discard(Document row) { bucket.delete(new ObjectId(row.getString("file_id"))); }

    byte[] read(Document row) {
        if (row==null || !(row.get("file_id") instanceof String value) || !ObjectId.isValid(value))
            throw new ResponseStatusException(NOT_FOUND);
        var id=new ObjectId(value);
        var file=bucket.find(com.mongodb.client.model.Filters.eq("_id",id)).first();
        if (file==null || file.getLength()>MAX || !row.get("id").equals(file.getFilename()) || file.getMetadata()==null
                || !row.get("audit_id").equals(file.getMetadata().get("audit_id"))) throw new ResponseStatusException(NOT_FOUND);
        var out=new ByteArrayOutputStream();
        bucket.downloadToStream(id,out);
        return out.toByteArray();
    }
}
