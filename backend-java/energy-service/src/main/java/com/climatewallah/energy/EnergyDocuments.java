package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.IndexOptions;
import jakarta.servlet.http.*;
import java.io.*;
import java.time.Instant;
import java.util.*;
import javax.imageio.ImageIO;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyDocuments {
    private final EnergyWorkspace workspace;
    private final AuditGrants grants;
    private final EnergyActivity activity;
    private final MongoDatabase db;
    private final MongoCollection<Document> docs;
    private final GridFSBucket bucket;
    private static final String SECTION="12_Document_Checklist";
    private static final Map<String,String> TYPES=Map.of("application/pdf","pdf","image/png","png","image/jpeg","jpg");

    EnergyDocuments(EnergyWorkspace workspace,AuditGrants grants,EnergyActivity activity,MongoDatabase db) {
        this.workspace=workspace;
        this.grants=grants;
        this.activity=activity;
        this.db=db;
        docs=db.getCollection("energy_documents");
        bucket=GridFSBuckets.create(db,"energy_files");
        docs.createIndex(new Document("id",1),new IndexOptions().unique(true));
        docs.createIndex(new Document("audit_id",1).append("slot",1),new IndexOptions().unique(true)
                .partialFilterExpression(exists("slot")));
        docs.createIndex(new Document("audit_id",1).append("created_at",1));
        docs.find(eq("removing",true)).forEach(this::cleanup);
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) { workspace.authorize(req,resp); }

    @GetMapping("/audits/{id}/documents")
    List<Document> documents(@PathVariable String id,@RequestAttribute("actor") Actor actor) {
        grants.scoped(id,actor,SECTION,false);
        return docs.find(and(eq("audit_id",id),ne("removing",true)))
                .projection(new Document("_id",0).append("file_id",0).append("slot",0).append("pendingActivity",0))
                .sort(new Document("created_at",1)).limit(100).into(new ArrayList<>());
    }

    static String type(byte[] raw) {
        if (raw.length>5 && raw[0]=='%' && raw[1]=='P' && raw[2]=='D' && raw[3]=='F' && raw[4]=='-') return "application/pdf";
        try (var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            var readers=ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new ResponseStatusException(BAD_REQUEST);
            var reader=readers.next();
            try {
                reader.setInput(stream);
                String mime="image/"+reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!TYPES.containsKey(mime) || (long)reader.getWidth(0)*reader.getHeight(0)>20_000_000L)
                    throw new ResponseStatusException(BAD_REQUEST);
                reader.read(0);
                return mime;
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException error) { throw new ResponseStatusException(BAD_REQUEST); }
    }

    private int slot(String id) {
        boolean[] used=new boolean[100];
        int legacy=0;
        for (var row : docs.find(eq("audit_id",id)).projection(new Document("slot",1)).limit(100)) {
            if (row.get("slot") instanceof Integer n && n>=0 && n<100) used[n]=true;
            else legacy++;
        }
        for (int i=0;i<100;i++) if (!used[i] && legacy--<=0) return i;
        throw new ResponseStatusException(CONFLICT);
    }

    @PostMapping("/audits/{id}/documents")
    Document upload(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestParam String label,
                    @RequestParam MultipartFile file) throws IOException {
        grants.scoped(id,actor,SECTION,true);
        label=label.strip();
        if (label.length()<2 || label.length()>150 || file.isEmpty()) throw new ResponseStatusException(BAD_REQUEST);
        if (file.getSize()>10_000_000) throw new ResponseStatusException(HttpStatus.valueOf(413));
        var raw=file.getBytes();
        String mime=type(raw);
        String name=Objects.toString(file.getOriginalFilename(),"document").replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1);
        if (name.isBlank() || name.length()>200 || name.chars().anyMatch(Character::isISOControl))
            throw new ResponseStatusException(BAD_REQUEST);
        var audit=grants.scoped(id,actor,SECTION,true);
        String did=UUID.randomUUID().toString();
        var meta=new Document("audit_id",id).append("kind","supporting_document");
        var row=new Document("id",did).append("audit_id",id).append("label",label).append("filename",name)
                .append("content_type",mime).append("size",raw.length).append("created_at",Instant.now().toString())
                .append("uploaded_by",actor.id()).append("uploaded_by_name",actor.name()).append("slot",slot(id));
        if (workspace.batch(audit)!=null) for (var item : List.of(row,meta))
            item.append("is_demo",true).append("demo_batch_id",workspace.batch(audit));
        var fid=bucket.uploadFromStream(did,new ByteArrayInputStream(raw),new GridFSUploadOptions().metadata(meta));
        row.put("file_id",fid.toHexString());
        try {
            grants.scoped(id,actor,SECTION,true);
            var details=new Document("document_id",did).append("label",label).append("after",new Document("file",name));
            activity.insert("energy_documents",row,EnergyActivity.event(audit,actor,"Supporting document uploaded",details,null));
        } catch (RuntimeException error) {
            // A failed event projection may follow a committed metadata write.
            if (docs.countDocuments(eq("file_id",fid.toHexString()))==0) bucket.delete(fid);
            if (error instanceof MongoWriteException write && write.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw error;
        }
        row.remove("slot");
        row.remove("file_id");
        return row;
    }

    private ObjectId fileId(Document row) {
        if (row==null || !(row.get("file_id") instanceof String raw) || !ObjectId.isValid(raw))
            throw new ResponseStatusException(NOT_FOUND);
        var fid=new ObjectId(raw);
        var file=bucket.find(eq("_id",fid)).first();
        if (file==null || file.getMetadata()==null || !row.get("audit_id").equals(file.getMetadata().get("audit_id"))
                || file.getLength()>10_000_000) throw new ResponseStatusException(NOT_FOUND);
        return fid;
    }

    private ResponseEntity<byte[]> download(Document row,String name,String type) {
        var stream=new ByteArrayOutputStream();
        bucket.downloadToStream(fileId(row),stream);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type))
                .header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=\""+name+"\"")
                .cacheControl(CacheControl.noStore()).body(stream.toByteArray());
    }

    @GetMapping("/audits/{id}/documents/{did}/file")
    ResponseEntity<byte[]> document(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor) {
        grants.scoped(id,actor,SECTION,false);
        var row=docs.find(and(eq("audit_id",id),eq("id",did),ne("removing",true))).first();
        if (row==null || !(row.get("content_type") instanceof String mime) || !TYPES.containsKey(mime))
            throw new ResponseStatusException(NOT_FOUND);
        return download(row,"supporting-document."+TYPES.get(mime),mime);
    }

    @GetMapping("/audits/{id}/bills/{bid}/file")
    ResponseEntity<byte[]> bill(@PathVariable String id,@PathVariable String bid,@RequestAttribute("actor") Actor actor) {
        grants.scoped(id,actor,"11_Energy_Bills",false);
        var row=db.getCollection("energy_bills").find(and(eq("audit_id",id),eq("id",bid))).first();
        return download(row,"electricity-bill.pdf","application/pdf");
    }

    private void cleanup(Document row) {
        var fid=new ObjectId(row.getString("file_id"));
        if (bucket.find(eq("_id",fid)).first()!=null) bucket.delete(fileId(row));
        docs.deleteOne(and(eq("id",row.get("id")),eq("removing",true),exists("pendingActivity.0",false)));
    }

    @DeleteMapping("/audits/{id}/documents/{did}")
    Document remove(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor) {
        var audit=grants.scoped(id,actor,"remove_documents",true);
        var query=and(eq("audit_id",id),eq("id",did),ne("removing",true),exists("pendingActivity.0",false));
        var row=docs.find(query).first();
        fileId(row);
        var details=new Document("document_id",did).append("label",row.get("label")).append("before",new Document("file",row.get("filename")));
        activity.change("energy_documents",query,new Document("$set",new Document("removing",true)),
                EnergyActivity.event(audit,actor,"Supporting document removed",details,null));
        cleanup(row);
        return new Document("ok",true);
    }
}
