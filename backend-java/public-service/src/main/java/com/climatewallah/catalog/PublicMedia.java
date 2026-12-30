package com.climatewallah.catalog;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api")
final class PublicMedia {
    private static final Map<String,String> TYPES=Map.ofEntries(
            Map.entry("jpg","image/jpeg"),Map.entry("jpeg","image/jpeg"),Map.entry("png","image/png"),
            Map.entry("webp","image/webp"),Map.entry("doc","application/msword"),Map.entry("pdf","application/pdf"),
            Map.entry("docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("xls","application/vnd.ms-excel"),Map.entry("dwg","application/acad"),
            Map.entry("zip","application/zip"),Map.entry("csv","text/csv"));
    private final ContentGuard guard;
    private final GridFSBucket bucket;
    private final MongoCollection<Document> media,documents;
    private final String origin;
    private final int limit;

    @Bean static jakarta.servlet.MultipartConfigElement siteUploads(@Value("${UPLOAD_MAX_SIZE_MB:10}") int mb) {
        long max=Math.multiplyExact(mb,1024L*1024);
        return new jakarta.servlet.MultipartConfigElement("",max+65536,max+131072,0);
    }

    PublicMedia(ContentGuard guard,MongoDatabase db,MongoClient client,@Value("${FRONTEND_URL:}") String origin,
                @Value("${UPLOAD_MAX_SIZE_MB:10}") int mb) {
        if (!db.getName().matches("cw_public_preview_[a-z0-9_]{1,30}") || mb<1 || mb>100)
            throw new IllegalArgumentException("Disposable media database required");
        this.guard=guard;
        this.origin=origin.replaceFirst("/+$","");
        limit=mb*1024*1024;
        media=db.getCollection("media");
        media.createIndex(new Document("created_at",-1));
        documents=db.getCollection("documents");
        documents.createIndex(new Document("id",1),new IndexOptions().unique(true));
        var storage=client.getDatabase(db.getName().replace("cw_public_","cw_docs_"));
        bucket=GridFSBuckets.create(storage,"uploads_fs");
    }

    @ModelAttribute void authorize(HttpServletRequest req,HttpServletResponse resp) {
        guard.authorize(req,resp);
    }

    private static String extension(String name) {
        return name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    }
    private static boolean signature(String type,byte[] data) {
        String start=HexFormat.of().formatHex(data,0,Math.min(16,data.length));
        return switch (type) {
            case "pdf" -> start.startsWith("255044462d");
            case "doc" -> start.startsWith("d0cf11e0a1b11ae1");
            case "docx" -> wordDocument(data);
            case "jpg","jpeg" -> start.startsWith("ffd8ff");
            case "png" -> start.startsWith("89504e470d0a1a0a");
            case "webp" -> start.startsWith("52494646") && start.startsWith("57454250",16);
            default -> false;
        };
    }
    private static boolean wordDocument(byte[] data) {
        try (var zip=new ZipInputStream(new ByteArrayInputStream(data))) {
            boolean manifest=false,document=false;
            int count=0,total=0;
            byte[] buffer=new byte[8192];
            for (var item=zip.getNextEntry();item!=null;item=zip.getNextEntry()) {
                if (++count>1500 || item.getName().endsWith("vbaProject.bin")) return false;
                manifest|=item.getName().equals("[Content_Types].xml");
                document|=item.getName().equals("word/document.xml");
                int n;
                while ((n=zip.read(buffer))!=-1) if ((total+=n)>50_000_000) return false;
            }
            return manifest && document;
        } catch (IOException | IllegalArgumentException e) { return false; }
    }

    private void remove(String key) {
        for (var file:bucket.find(eq("filename",key))) bucket.delete(file.getObjectId());
    }

    private Document upload(MultipartFile part,boolean image,boolean capability) throws IOException {
        String original=Objects.toString(part.getOriginalFilename(),"");
        String ext=extension(original);
        var allow=image?Set.of("jpg","jpeg","png","webp"):capability?Set.of("pdf"):Set.of("pdf","doc","docx");
        if (part.getSize()>limit || !allow.contains(ext) || !TYPES.get(ext).equals(part.getContentType())
                || original.length()>255 || original.contains("/") || original.contains("\\") ||
                original.chars().anyMatch(Character::isISOControl)) throw new ResponseStatusException(BAD_REQUEST);
        var bytes=part.getBytes();
        if (!signature(ext,bytes)) throw new ResponseStatusException(BAD_REQUEST);
        String filename=(capability?"capability-":"")+UUID.randomUUID().toString().replace("-","")+"."+("jpeg".equals(ext)?"jpg":ext);
        String key=(image?"images/":"documents/")+filename;
        var meta=new Document("originalName",original).append("contentType",TYPES.get(ext));
        var blob=bucket.uploadFromStream(key,new ByteArrayInputStream(bytes),new GridFSUploadOptions().metadata(meta));
        var result=new Document("filename",filename).append("url",origin+"/api/uploads/"+key)
                .append("size",bytes.length).append("original_name",original);
        Document prior=null;
        try {
            if (image) {
                result.append("id",UUID.randomUUID().toString()).append("created_at",Instant.now().toString()).append("content_type",TYPES.get(ext));
                media.insertOne(new Document(result));
            } else if (capability) {
                result.append("id","capability").append("updated_at",Instant.now().toString());
                prior=documents.findOneAndUpdate(eq("id","capability"),new Document("$set",result),
                        new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.BEFORE));
            }
        } catch (com.mongodb.MongoWriteException failure) {
            bucket.delete(blob);
            throw failure;
        }
        if (prior!=null && prior.get("filename") instanceof String old && old.matches("capability-[a-f0-9]{32}[.]pdf"))
            remove("documents/"+old);
        return result;
    }

    @PostMapping("/admin/uploads")
    Document image(@RequestParam MultipartFile file) throws IOException { return upload(file,true,false); }
    @PostMapping("/admin/uploads/document")
    Document document(@RequestParam MultipartFile file) throws IOException { return upload(file,false,false); }
    @PostMapping("/admin/capability-profile")
    Document capability(@RequestParam MultipartFile file) throws IOException { return upload(file,false,true); }
    @GetMapping("/admin/uploads")
    List<Document> list() {
        return media.find().projection(new Document("_id",0)).sort(new Document("created_at",-1)).limit(1000).into(new ArrayList<>());
    }
    @DeleteMapping("/admin/uploads/{mid}")
    Document delete(@PathVariable String mid) {
        var row=media.find(eq("id",mid)).first();
        if (row!=null) {
            remove("images/"+row.getString("filename"));
            media.deleteOne(eq("_id",row.get("_id")));
        }
        return new Document("message","Deleted");
    }

    ResponseEntity<byte[]> serve(String directory,String filename) {
        if (filename.contains("/") || filename.contains("\\") || filename.startsWith(".")) throw new ResponseStatusException(NOT_FOUND);
        var file=bucket.find(eq("filename",directory+"/"+filename)).first();
        if (file==null) throw new ResponseStatusException(NOT_FOUND);
        if (file.getLength()>limit) throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(413));
        String type=TYPES.getOrDefault(extension(filename),"application/octet-stream");
        String original=file.getMetadata()==null?filename:Objects.toString(file.getMetadata().get("originalName"),filename);
        String disposition=type.startsWith("image/") || type.equals("application/pdf")?"inline":"attachment";
        var buffer=new ByteArrayOutputStream();
        bucket.downloadToStream(file.getObjectId(),buffer);
        return ResponseEntity.ok().header("Content-Type",type).header("Content-Security-Policy","sandbox")
                .header("X-Content-Type-Options","nosniff").header("Cache-Control","public, max-age=86400")
                .header("Content-Disposition",disposition+"; filename*=UTF-8''"+URLEncoder.encode(original,StandardCharsets.UTF_8).replace("+","%20"))
                .body(buffer.toByteArray());
    }
}

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api")
final class MediaDownloads {
    private final PublicMedia media;
    MediaDownloads(PublicMedia media) { this.media=media; }

    @GetMapping("/uploads/images/{filename}")
    ResponseEntity<byte[]> imageFile(@PathVariable String filename) { return media.serve("images",filename); }
    @GetMapping("/uploads/documents/{filename}")
    ResponseEntity<byte[]> documentFile(@PathVariable String filename) { return media.serve("documents",filename); }
    @GetMapping("/uploads/payment/{filename}")
    ResponseEntity<byte[]> paymentFile(@PathVariable String filename) { return media.serve("payment",filename); }

}
