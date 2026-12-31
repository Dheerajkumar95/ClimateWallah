package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.climatewallah.platform.web.*;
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
import org.springframework.beans.factory.annotation.Value;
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

    private static final int VERSIONS=20;
    private final EditPlanner planner;

    EnergyDocuments(EnergyWorkspace workspace,AuditGrants grants,EnergyActivity activity,MongoDatabase db,
                    @Value("${CW_AI_BRIDGE_PORT:18912}") int port,@Value("${CW_AI_BRIDGE_TOKEN:}") String token) {
        planner=new EditPlanner(port,token);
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
                .projection(new Document("_id",0).append("file_id",0).append("edited.changes.file.file_id",0).append("slot",0).append("pendingActivity",0))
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
    ResponseEntity<byte[]> document(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor,
                                    @RequestParam(required=false) Integer version) {
        grants.scoped(id,actor,SECTION,false);
        var row=docs.find(and(eq("audit_id",id),eq("id",did),ne("removing",true))).first();
        if (version!=null) {
            // The files that an edited document was made from. Number 0 is the original.
            var earlier=versions(row);
            if (version<0 || version>=earlier.size()) throw new ResponseStatusException(NOT_FOUND);
            row=earlier.get(version);
        }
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
        var files=new ArrayList<>(versions(row));
        files.add(row);
        for (var file:files) if (bucket.find(eq("_id",new ObjectId(file.getString("file_id")))).first()!=null) bucket.delete(fileId(file));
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

    // Editing. The person who may attach documents may edit them. Every earlier version stays stored.

    private static List<Document> changes(Document row) {
        return row==null || !(row.get("edited") instanceof Document edited)?List.of():edited.getList("changes",Document.class,List.of());
    }
    private static List<Document> versions(Document row) {
        return changes(row).stream().map(change->new Document(change.get("file",Document.class)).append("audit_id",row.get("audit_id"))).toList();
    }

    private Document editable(String id,String did,Actor actor) {
        grants.scoped(id,actor,SECTION,true);
        var row=docs.find(and(eq("audit_id",id),eq("id",did),ne("removing",true))).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND,"This document was removed. Refresh the page.");
        return row;
    }

    private FileEditor.Source source(Document row) {
        var out=new ByteArrayOutputStream();
        bucket.downloadToStream(fileId(row),out);
        // The stored type was checked at the upload. The name comes from the person and can have any ending.
        String name=row.getString("filename"),ending="."+TYPES.get(row.getString("content_type"));
        if (!FileEditor.supports(name)) name+=ending;
        else if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")!=ending.equals(".pdf")) name=name.substring(0,name.lastIndexOf('.'))+ending;
        return new FileEditor.Source(name,out.toByteArray());
    }

    private static Document body(Map<String,Object> data) {
        // The driver reads nested objects as documents, as the editor expects them.
        try { return Document.parse(new Document(data).toJson()); }
        catch (RuntimeException unknown) { throw new ResponseStatusException(UNPROCESSABLE_ENTITY); }
    }

    private FileEditor.Edited apply(String id,Document row,Document body) {
        if (!(body.getOrDefault("steps",List.of()) instanceof List<?> all) || !all.stream().allMatch(Document.class::isInstance))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return FileEditor.apply(source(row),body.getList("steps",Document.class,List.of()),other->{
            var file=docs.find(and(eq("audit_id",id),eq("id",other),ne("removing",true))).first();
            return file==null?null:source(file);
        });
    }

    private static int page(Document body) {
        if (!(body.getOrDefault("page",1) instanceof Integer n) || n<1) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return n;
    }

    @PostMapping("/audits/{id}/documents/{did}/edit/preview")
    Document preview(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        var body=body(data);
        var result=apply(id,editable(id,did,actor),body);
        return PagePreview.render(result.data(),result.name(),page(body)).append("changes",result.changes()).append("size",result.data().length);
    }

    @PostMapping("/audits/{id}/documents/{did}/edit/plan")
    Document plan(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        var body=body(data);
        var row=editable(id,did,actor);
        if (!Boolean.TRUE.equals(body.get("consent")))
            throw new ResponseStatusException(FORBIDDEN,"Allow sending this file to the AI service first.");
        if (actor.batch()!=null || Boolean.TRUE.equals(row.get("is_demo")))
            throw new ResponseStatusException(FORBIDDEN,"AI help is not available for demo projects.");
        if (!(body.get("instruction") instanceof String words) || words.strip().length()<3 || words.length()>1000)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"Describe the change in 3 to 1000 letters.");
        var current=apply(id,row,body);
        return planner.plan(words.strip(),page(body),new FileEditor.Source(current.name(),current.data()));
    }

    @PostMapping("/audits/{id}/documents/{did}/edit")
    Document edit(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor,@RequestBody Map<String,Object> data) {
        var row=editable(id,did,actor);
        var changes=new ArrayList<>(changes(row));
        if (changes.size()>=VERSIONS)
            throw new ResponseStatusException(CONFLICT,"This file has "+VERSIONS+" edited versions. Restore the original or upload a new file.");
        var result=apply(id,row,body(data));
        if (result.changes().isEmpty()) throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"Make a change first.");
        if (result.data().length>10_000_000)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"The edited file is larger than 10 MB. Reduce the size of the photo or remove pages.");
        var from=new Document("file_id",row.get("file_id"));
        for (var key:List.of("filename","content_type","size")) from.append(key,row.get(key));
        changes.add(new Document("file",from).append("at",Instant.now().toString()).append("by",actor.name()).append("by_id",actor.id())
                .append("role",actor.role()).append("steps",result.changes()));
        return store(id,row,actor,result.name(),result.data(),new Document("changes",changes),"Supporting document edited",result.changes());
    }

    @PostMapping("/audits/{id}/documents/{did}/edit/restore")
    Document restore(@PathVariable String id,@PathVariable String did,@RequestAttribute("actor") Actor actor) {
        var row=editable(id,did,actor);
        // The edited versions leave the audit, so this needs the right to remove documents too.
        grants.scoped(id,actor,"remove_documents",true);
        var earlier=versions(row);
        if (earlier.isEmpty()) throw new ResponseStatusException(CONFLICT,"This file is the original.");
        var out=new ByteArrayOutputStream();
        bucket.downloadToStream(fileId(earlier.getFirst()),out);
        var saved=store(id,row,actor,earlier.getFirst().getString("filename"),out.toByteArray(),null,"Original document restored",null);
        var unused=new ArrayList<>(earlier);
        unused.add(row);
        for (var file:unused) bucket.delete(fileId(file));
        return saved;
    }

    private Document store(String id,Document row,Actor actor,String name,byte[] data,Document edited,String event,List<String> steps) {
        String did=row.getString("id");
        var meta=new Document("audit_id",id).append("kind","supporting_document");
        for (var key:List.of("is_demo","demo_batch_id")) if (row.containsKey(key)) meta.append(key,row.get(key));
        var fid=bucket.uploadFromStream(did,new ByteArrayInputStream(data),new GridFSUploadOptions().metadata(meta));
        var set=new Document("file_id",fid.toHexString()).append("filename",name).append("content_type",type(data)).append("size",data.length);
        if (edited!=null) set.append("edited",edited);
        var update=new Document("$set",set);
        if (edited==null) update.append("$unset",new Document("edited",""));
        try {
            var audit=grants.scoped(id,actor,SECTION,true);
            var details=new Document("document_id",did).append("label",row.get("label")).append("before",new Document("file",row.get("filename")))
                    .append("after",new Document("file",name));
            if (steps!=null) details.append("changes",steps);
            activity.change("energy_documents",and(eq("audit_id",id),eq("id",did),eq("file_id",row.get("file_id")),ne("removing",true)),
                    update,EnergyActivity.event(audit,actor,event,details,null));
        } catch (RuntimeException error) {
            // A failed event projection may follow a committed metadata write.
            if (docs.countDocuments(eq("file_id",fid.toHexString()))==0) bucket.delete(fid);
            throw error;
        }
        return docs.find(eq("id",did)).projection(new Document("_id",0).append("file_id",0).append("edited.changes.file.file_id",0)
                .append("slot",0).append("pendingActivity",0)).first();
    }
}
