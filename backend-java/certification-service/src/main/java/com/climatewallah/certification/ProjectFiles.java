package com.climatewallah.certification;

import java.util.*;
import java.io.*;
import java.util.zip.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import com.mongodb.client.gridfs.*;
import org.apache.pdfbox.pdmodel.*;
import jakarta.servlet.http.*;
import org.bson.Document;
import com.climatewallah.platform.web.*;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.certification.Checklist.*;
import static com.climatewallah.certification.ProjectStore.*;
import com.climatewallah.certification.ProjectStore.Actor;

@RestController
@Profile("project-preview")
@RequestMapping("/api")
final class ProjectFiles {
    private final ProjectStore store;
    ProjectFiles(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }

    static final int LIMIT=15*1024*1024;
    private static final Set<String> ALLOWED=Set.of(".pdf",".doc",".docx",".xls",".xlsx",".csv",".png",".jpg",".jpeg",".webp",".dwg",".zip");
    private GridFSBucket bucket() { return GridFSBuckets.create(store.db,"certification_files"); }

    private static List<Document> files(Document p,String key) {
        if (key==null) return rows(p,"media");
        require(!key.startsWith("$") && !key.contains(".") && criteria(p).containsKey(key),UNPROCESSABLE_ENTITY);
        return rows(doc(p,"evidence"),key);
    }
    private static Document find(List<Document> records,String id) {
        return records.stream().filter(r->id.equals(r.get("id"))).findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
    }
    private static Document field(Document p,String key,List<Document> records) {
        return key==null?new Document("media",records):new Document("evidence",new Document(doc(p,"evidence")).append(key,records));
    }
    private static String mime(String name) {
        return switch(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT)) {
            case "jpg","jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "pdf" -> "application/pdf";
            case "csv" -> "text/csv";
            case "doc","docx","xls","xlsx","zip","dwg" -> "application/octet-stream";
            default -> throw new ResponseStatusException(BAD_REQUEST);
        };
    }
    /** Advisory checks for the readiness page. The digest finds the same file under two requirements. */
    static Document screening(String ext,byte[] bytes) {
        var flags=new ArrayList<String>();
        if (!Set.of(".pdf",".jpg",".jpeg",".png",".docx",".xlsx",".webp").contains(ext)) flags.add("Format needs manual review");
        else if (ext.equals(".pdf")) {
            var text=new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!text.substring(Math.max(0,text.length()-4096)).contains("%%EOF")) flags.add("PDF may be incomplete");
            if (text.contains("/Encrypt")) flags.add("Check PDF access restrictions");
        }
        try {
            return new Document("digest",HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))).append("flags",flags);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    static void inspect(String ext,byte[] bytes) {
        var magic=new String(bytes,0,Math.min(12,bytes.length),java.nio.charset.StandardCharsets.ISO_8859_1);
        require(switch(ext) {
            case ".pdf" -> magic.startsWith("%PDF-");
            case ".jpg",".jpeg" -> magic.startsWith("\u00ff\u00d8\u00ff");
            case ".png" -> magic.startsWith("\u0089PNG\r\n\032\n");
            case ".webp" -> magic.startsWith("RIFF") && magic.endsWith("WEBP");
            case ".docx",".xlsx",".zip" -> magic.startsWith("PK\003\004");
            case ".doc",".xls" -> magic.startsWith("\u00d0\u00cf\u0011\u00e0");
            case ".dwg" -> magic.startsWith("AC10");
            case ".csv" -> !magic.contains("\0");
            default -> false;
        },UNPROCESSABLE_ENTITY);
    }
    @PostMapping("/client/projects/{project_id}/files")
    Document upload(@PathVariable String project_id,@RequestAttribute("actor") Actor a,@RequestParam MultipartFile file,
                    @RequestParam(defaultValue="evidence") String scope,@RequestParam(required=false) String criterion_id,
                    @RequestParam(required=false) String replace_id,@RequestParam(required=false) String stage,
                    @RequestParam(defaultValue="") String document) throws IOException {
        var p=store.load(project_id,a,"client");
        editable(p);
        return persist(p,a,file,scope,criterion_id,replace_id,stage,document,new Document(),null,null);
    }
    Document persist(Document p,Actor a,MultipartFile file,String scope,String criterion_id,String replace_id,String stage,
                     String document,Document fields,Document event,String source) throws IOException {
        require(file.getSize()>0,UNPROCESSABLE_ENTITY,"Choose a non-empty file.");
        require(file.getSize()<=LIMIT,BAD_REQUEST,"File too large (max 15 MB).");
        return persistBytes(p,a,Objects.toString(file.getOriginalFilename(),""),file.getBytes(),scope,criterion_id,replace_id,stage,document,fields,event,source,null);
    }
    /** An edited file carries its earlier versions with it. They stay readable, also when the project is still a draft. */
    Document persistBytes(Document p,Actor a,String name,byte[] raw,String scope,String criterion_id,String replace_id,
                                  String stage,String document,Document fields,Document event,String source,Document edited) {
        String project_id=p.getString("id");
        require(scope.equals(criterion_id==null?"media":"evidence"),UNPROCESSABLE_ENTITY,"Choose the attachment destination.");
        var records=new ArrayList<>(files(p,criterion_id));
        var old=replace_id==null?null:records.stream().filter(r->replace_id.equals(r.get("id"))).findFirst().orElse(null);
        require(replace_id==null || old!=null,CONFLICT,"Attachment changed. Refresh to continue.");
        if (old!=null) {
            stage=old.getString("stage");
            document=old.getString("document");
        }
        if (criterion_id!=null) {
            if (stage!=null) require(Set.of("Certification","Precertification").contains(stage)
                    && p.getList("evidence_stages",String.class,List.of(stage)).contains(stage),UNPROCESSABLE_ENTITY,"Unknown document stage.");
            if (document!=null && !document.isEmpty()) require(stage!=null &&
                    doc(criteria(p).get(criterion_id),"documents").getList(stage,String.class,List.of()).contains(document),UNPROCESSABLE_ENTITY,"Unknown evidence label.");
        }
        require(name.length()<=255 && name.lastIndexOf('.')>0 && !name.matches(".*[\\p{Cntrl}/\\\\].*"),BAD_REQUEST);
        var ext=name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT);
        require(ALLOWED.contains(ext),BAD_REQUEST,"File type "+ext+" not allowed.");
        inspect(ext,raw);
        String id=uid().replace("-",""),filename=id+ext;
        var row=new Document("id",id).append("original_name",name).append("filename",filename).append("uploaded_by",a.id())
                .append("scope",scope).append("uploaded_at",now()).append("content_type",mime(filename)).append("size",raw.length)
                .append("url","/api/uploads/evidence/"+project_id+"/"+filename).append("status","pending").append("review",null)
                .append("screening",screening(ext,raw));
        if (criterion_id!=null) row.append("criterion_id",criterion_id).append("stage",stage).append("document",document);
        if(source!=null)row.put("source_file",source);
        if(edited!=null)row.put("edited",edited);
        if("Reviewer update".equals(event==null?null:event.get("kind")))row.put("uploaded_role",a.role());
        if (old==null) records.add(row); else records.set(records.indexOf(old),row);
        var fid=write(project_id,id,filename,raw);
        try {
            fields.putAll(field(p,criterion_id,records));
            if(event==null)event=doc(ProjectReview.history(criterion_id,a,old!=null&&!a.id().equals(p.get("client_id"))?"Evidence replaced":"Evidence",
                    old==null?null:new Document("file",old.get("original_name")),new Document("file",name).append("id",id)),"score_history");
            event.append("file_id",id).append("file",name);
            // General project media has no requirement, so it does not belong to the assessment history.
            store.save(p,fields,criterion_id==null?new Document():new Document("score_history",event));
        } catch (ResponseStatusException ex) { bucket().delete(fid); throw ex; }
        if (old!=null && edited==null) discardDraft(p,old);
        return row;
    }
    private org.bson.types.ObjectId write(String project,String id,String filename,byte[] raw) {
        return bucket().uploadFromStream(filename,new ByteArrayInputStream(raw),new com.mongodb.client.gridfs.model.GridFSUploadOptions()
                .metadata(new Document("project_id",project).append("id",id)));
    }
    /** The files that an edited file was made from, the untouched original first. */
    static List<Document> versions(Document record) {
        return rows(doc(record,"edited"),"changes").stream().map(change->doc(change,"file")).toList();
    }

    private void discardDraft(Document p,Document record) {
        if (!"draft".equals(p.get("status"))) return;
        for (var id:java.util.stream.Stream.concat(java.util.stream.Stream.of(record),versions(record).stream()).map(f->f.get("id")).toList()) {
            var stored=bucket().find(and(eq("metadata.project_id",p.get("id")),eq("metadata.id",id))).first();
            if (stored!=null) bucket().delete(stored.getObjectId());
        }
    }

    @DeleteMapping("/client/projects/{project_id}/files/{file_id}")
    Document delete(@PathVariable String project_id,@PathVariable String file_id,@RequestAttribute("actor") Actor a,
                    @RequestParam(required=false) String criterion_id) {
        var p=store.load(project_id,a,"client");
        editable(p);
        var records=new ArrayList<>(files(p,criterion_id));
        var old=find(records,file_id);
        records.remove(old);
        store.save(p,field(p,criterion_id,records),criterion_id==null?new Document():ProjectReview.history(criterion_id,a,"Evidence",
                new Document("file",old.get("original_name")),new Document("file","Removed").append("id",file_id),file_id));
        discardDraft(p,old);
        return new Document("deleted",true);
    }

    @PostMapping("/reviewer/projects/{project_id}/evidence/{file_id}/review")
    Document review(@PathVariable String project_id,@PathVariable String file_id,@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        var p=store.load(project_id,a,"reviewer");
        require(Set.of("submitted","assigned","under_review").contains(p.get("status")),CONFLICT);
        String key=text(b,"criterion_id",1,250),state=text(b,"status",1,15);
        require(Set.of("approved","rejected").contains(state),UNPROCESSABLE_ENTITY);
        var files=new ArrayList<>(files(p,key));
        var old=find(files,file_id);
        var review=new Document("status",state).append("comment",b.get("comment")==null?null:text(b,"comment",0,4000))
                .append("by",a.name()).append("at",now());
        files.set(files.indexOf(old),new Document(old).append("status",state).append("review",review));
        store.save(p,field(p,key,files),ProjectReview.history(key,a,"File review",pick(old,"id original_name status").append("file",old.get("original_name")),review,file_id));
        return new Document("updated",true).append("review",review);
    }

    byte[] read(Document p,Document record) {
        var file=bucket().find(and(eq("metadata.project_id",p.get("id")),eq("metadata.id",record.get("id")),
                eq("filename",record.get("filename")))).first();
        require(file!=null && file.getLength()<=LIMIT,NOT_FOUND);
        var stream=new ByteArrayOutputStream();
        bucket().downloadToStream(file.getObjectId(),stream);
        return stream.toByteArray();
    }
    private List<Document> evidence(Document p) {
        var rows=new ArrayList<Document>();
        for (String key:doc(p,"evidence").keySet()) rows.addAll(rows(doc(p,"evidence"),key));
        return rows;
    }
    /** Images and PDFs open in the browser under their original name. Every other type downloads. */
    private static ResponseEntity<byte[]> stored(byte[] data,String mime,String original) {
        String kind=mime.startsWith("image/")||mime.equals("application/pdf")?"inline":"attachment";
        String plain=original.replaceAll("[^A-Za-z0-9._ -]","").strip();
        if(plain.isEmpty())plain="download";
        return ResponseEntity.ok().header("Content-Type",mime).header("X-Content-Type-Options","nosniff").header("Content-Security-Policy","sandbox")
                .header("Content-Disposition",kind+"; filename=\""+plain.substring(0,Math.min(120,plain.length()))+"\"; filename*=UTF-8''"
                        +java.net.URLEncoder.encode(original,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20")).body(data);
    }
    @GetMapping("/uploads/evidence/{project_id}/{filename}")
    ResponseEntity<byte[]> get(@PathVariable String project_id,@PathVariable String filename,@RequestAttribute("actor") Actor a) {
        var room=Room.open(store,project_id,a);
        room.need("download");
        var p=room.p();
        var files=new ArrayList<Document>();
        for(String key:doc(p,"evidence").keySet())if(room.permitted(key,"download"))files.addAll(rows(doc(p,"evidence"),key));
        if(room.member()==null)files.addAll(rows(p,"media"));
        require(filename.matches("[a-zA-Z0-9_-]+[.][a-zA-Z0-9]+"),NOT_FOUND);
        for (var f:List.copyOf(files)) files.addAll(versions(f));
        for (var f:files) if (filename.equals(f.get("filename"))) return stored(read(p,f),mime(filename),Objects.toString(f.get("original_name"),filename));
        throw new ResponseStatusException(NOT_FOUND);
    }
    @GetMapping("/uploads/evidence/preview/{pid}/{source}/{fid}")
    ResponseEntity<Document> preview(@PathVariable String pid,@PathVariable String source,@PathVariable String fid,@RequestParam(defaultValue="1") int page,
                     @RequestAttribute("actor") Actor a) {
        var room=Room.open(store,pid,a);
        var p=room.p();
        String name;
        byte[] bytes;
        if (source.equals("chat")) {
            room.need("read_chat");
            var message=store.db.getCollection("room_messages").find(and(eq("project",pid),eq("id",fid))).first();
            require(message!=null && message.get("key")!=null,NOT_FOUND,"Attachment no longer available.");
            name=message.getString("filename");
            bytes=RoomChat.stored(store,pid,message);
        } else {
            require(source.equals("evidence"),NOT_FOUND);
            var record=evidence(p).stream().filter(f->fid.equals(f.get("id"))||versions(f).stream().anyMatch(v->fid.equals(v.get("id")))).findFirst()
                    .orElseThrow(()->new ResponseStatusException(NOT_FOUND));
            require(room.member()==null||room.permitted(record.get("criterion_id",""),"documents"),FORBIDDEN);
            var file=fid.equals(record.get("id"))?record:find(versions(record),fid);
            name=file.getString("filename");
            bytes=read(p,file);
        }
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(PagePreview.render(bytes,name,page));
    }

    private String person(Object id) {
        var user=id==null?null:store.users.find(eq("id",id)).first();
        return user==null?"-":Objects.toString(user.get("name"),"-");
    }
    /** What the client claimed, what the reviewer recommended and how much of the evidence is approved. */
    private static String scorecard(Document p,Document row) {
        String id=row.getString("id");
        var claim=doc(doc(p,"responses"),id);
        var advice=doc(doc(p,"reviewer_recommendations"),id);
        var evidence=rows(doc(p,"evidence"),id);
        boolean met=yes(row,"mandatory");
        return "Client  "+(met?yes(claim,"met")?"Met":"Not met":claim.getOrDefault("claimed_points",0))
                +"  /  Reviewer  "+(met?yes(advice,"met")?"Met":"Not met":advice.getOrDefault("recommended_points",0)+" of "+row.get("max_points"))
                +"  /  Evidence  "+(evidence.isEmpty()?"None":evidence.stream().filter(f->"approved".equals(f.get("status"))).count()+" of "+evidence.size()+" approved");
    }

    @GetMapping("/uploads/certificates/{filename}")
    ResponseEntity<byte[]> report(@PathVariable String filename,@RequestAttribute("actor") Actor a) throws IOException {
        String suffix=List.of("-certificate.pdf","-docket.pdf","-review-report.pdf").stream()
                .filter(filename::endsWith).findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
        require(filename.matches("[A-Za-z0-9_-]+[.]pdf"),NOT_FOUND);
        var p=store.load(filename.substring(0,filename.length()-suffix.length()),a,"client","reviewer","admin");
        var record=doc(p,"official_record");
        require(!record.isEmpty() && ("certified".equals(record.get("decision")) || suffix.equals("-review-report.pdf")),NOT_FOUND);
        // A document that was issued before the move to this service stays as it was, until a new decision replaces it.
        var issued=GridFSBuckets.create(store.db,"issued_documents");
        var kept=issued.find(and(eq("filename",filename),eq("metadata.finalized_at",record.get("finalized_at")))).first();
        if (kept!=null) {
            var bytes=new ByteArrayOutputStream();
            issued.downloadToStream(kept.getObjectId(),bytes);
            return document(bytes.toByteArray(),filename);
        }
        boolean review=suffix.equals("-review-report.pdf");
        var lines=new ArrayList<String>();
        lines.add("ClimateWallah  /  Internal assessment");
        lines.add(suffix.equals("-certificate.pdf")?"Internal certificate":suffix.equals("-docket.pdf")?"Score docket":"Project review report");
        lines.add("Project  "+p.get("name"));
        lines.add("Programme  "+p.get("certification_type")+"  /  "+p.get("project_type"));
        if (review) {
            lines.add("Occupancy  "+Objects.toString(p.get("occupancy_type"),"-"));
            lines.add("Client  "+person(p.get("client_id")));
            lines.add("Reviewer  "+person(p.get("reviewer_id")));
        }
        lines.add("Decision  "+record.get("decision")+"  /  "+record.get("band"));
        lines.add("Score  "+record.get("final_total")+" / "+record.get("total_max"));
        for (String k:List.of("certificate_number","issued_date","valid_until","finalized_at","notes"))
            if (record.get(k)!=null) lines.add(k.replace('_',' ')+"  "+record.get(k));
        lines.add("Internal review only. This does not represent an external authority award.");
        if (!suffix.equals("-certificate.pdf")) for (var section:rows(template(p),"categories")) {
            lines.add("");
            lines.add(section.getString("name"));
            for (var row:rows(section,"criteria")) {
                var value=doc(doc(p,"final_responses"),row.getString("id"));
                lines.add(row.get("code")+"  "+row.get("name")+"  /  "+(yes(row,"mandatory")?
                        yes(value,"met")?"Met":"Not met":value.getOrDefault("final_points",0)+" of "+row.get("max_points")));
                if (review) lines.add(scorecard(p,row));
                if (review && value.get("feedback")!=null) lines.add("Feedback  "+value.get("feedback"));
            }
        }
        if (review) {
            lines.add("");
            lines.add("Recommended score  "+score(p,doc(p,"reviewer_recommendations"),"recommended_points").get("claimed_total")+" / "+record.get("total_max"));
            lines.add("Reviewer observations");
            String comment=Objects.toString(p.get("reviewer_comment"),"").strip();
            lines.addAll((comment.isEmpty()?"No reviewer comments were recorded.":comment).lines().toList());
        }
        try (var pdf=new PDDocument();var stream=new ByteArrayOutputStream()) {
            var writer=new PdfText(pdf);
            record Line(String text,int size) {}
            var wrapped=new ArrayList<Line>();
            for (int i=0;i<lines.size();i++) {
                int size=i<2?16:10;
                for (String part:writer.wrap(Objects.toString(lines.get(i),""),size,false,522)) wrapped.add(new Line(part,size));
            }
            for (int i=0;i<wrapped.size();i+=39) {
                var page=new PDPage();
                pdf.addPage(page);
                try(var content=new PDPageContentStream(pdf,page)) {
                    for (int k=i;k<Math.min(i+39,wrapped.size());k++)
                        writer.draw(content,wrapped.get(k).text(),45,740-(k-i)*17,wrapped.get(k).size(),false,java.awt.Color.BLACK);
                }
            }
            pdf.save(stream);
            return document(stream.toByteArray(),filename);
        }
    }
    private static ResponseEntity<byte[]> document(byte[] data,String filename) {
        String title=filename.endsWith("-certificate.pdf")?"RES-Certificate.pdf":filename.endsWith("-docket.pdf")?"RES-Docket.pdf":"ClimateWallah-Review-Report.pdf";
        return ResponseEntity.ok().header("Content-Type","application/pdf").header("X-Content-Type-Options","nosniff")
                .header("Content-Disposition","inline; filename=\""+title+"\"; filename*=UTF-8''"+title).body(data);
    }

    private static List<Document> edits(Document file) {
        return rows(doc(file,"edited"),"changes").stream().map(change->pick(change,"at by role steps").append("from",doc(change,"file").get("original_name"))).toList();
    }
    private static void entry(ZipOutputStream zip,String name,byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }
    @GetMapping("/client/projects/{project_id}/handoff")
    void handoff(@PathVariable String project_id,@RequestAttribute("actor") Actor a,HttpServletResponse response) throws IOException {
        var p=store.load(project_id,a,"client");
        require("certified".equals(p.get("status")) && "certified".equals(doc(p,"official_record").get("decision")),CONFLICT,
                "Internal assessment approval required.");
        var overview=pick(p,"name project_type certification_type occupancy_type building_info location version submitted_at final_score");
        var sections=new ArrayList<Document>();
        overview.append("checklist_version",template(p).get("version")).append("sections",sections);
        var lines=new StringBuilder("ClimateWallah internal assessment\n").append(p.get("name")).append("\n");
        long total=0;
        var path=java.nio.file.Files.createTempFile("cw-assessment-",".zip");
        try {
            try(var zip=new ZipOutputStream(java.nio.file.Files.newOutputStream(path))) {
                for (var c:rows(template(p),"categories")) {
                    var criteria=new ArrayList<Document>();
                    sections.add(new Document("name",c.get("name")).append("criteria",criteria));
                    for (var row:rows(c,"criteria")) {
                        String key=row.getString("id");
                        var files=new ArrayList<Document>();
                        var result=doc(doc(p,"final_responses"),key).get(yes(row,"mandatory")?"met":"final_points");
                        criteria.add(pick(row,"code name mandatory").append("maximum",row.get("max_points"))
                                .append("claim",pick(doc(doc(p,"responses"),key),"met claimed_points notes"))
                                .append("internal_result",result).append("files",files));
                        lines.append(row.get("code")).append("  ").append(row.get("name")).append("  ").append(result).append("\n");
                        for (var file:rows(doc(p,"evidence"),key)) {
                            if ("rejected".equals(file.get("status"))) continue;
                            String name=file.getString("filename");
                            require(name.matches("[A-Za-z0-9_-]+[.][A-Za-z0-9]+"),CONFLICT);
                            String stage=Objects.toString(file.get("stage"),"");
                            if (!Set.of("Precertification","Certification").contains(stage)) stage="Unclassified";
                            var bytes=read(p,file);
                            total+=bytes.length;
                            require(total<=250L*1024*1024,CONFLICT);
                            String dest=String.format(Locale.ROOT,"section-%02d/item-%02d/%s/%03d-%s",sections.size(),criteria.size(),stage,files.size()+1,name);
                            entry(zip,dest,bytes);
                            files.add(new Document("path",dest).append("original_name",file.get("original_name")).append("review",file.get("status")));
                            if (!versions(file).isEmpty()) files.getLast().append("edited",edits(file));
                        }
                    }
                }
                entry(zip,"assessment.json",overview.toJson().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(zip,"Scorecard.txt",lines.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(zip,"README.txt","Internal assessment only. Check all evidence before manual submission. No external filing or award.".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            response.setContentType("application/zip");
            response.setHeader("Content-Disposition","attachment; filename=\"ClimateWallah-assessment.zip\"");
            java.nio.file.Files.copy(path,response.getOutputStream());
        } finally { java.nio.file.Files.deleteIfExists(path); }
    }
    private Document target(String id,Actor a){
        var p=store.load(id,a,"client");
        require(Set.of("draft","changes_requested").contains(p.get("status")),FORBIDDEN);
        return p;
    }
    private boolean reusable(Document p,Document f){
        return !"rejected".equals(f.get("status"))&&Objects.equals(p.get("evidence_stage"),f.get("stage"));
    }
    @GetMapping("/collaboration/{pid}/library")
    List<Document> library(@PathVariable String pid,@RequestAttribute("actor") Actor a){
        String denied="Only the owner of an editable project can reuse evidence.";
        require(Room.open(store,pid,a).owner(),FORBIDDEN,denied);
        var p=store.load(pid,a,"client");
        require(Set.of("draft","changes_requested").contains(p.get("status")),FORBIDDEN,denied);
        var valid=criteria(p);
        var list=new ArrayList<Document>();
        for(var src:store.projects.find(and(eq("client_id",a.id()),ne("status","deleted"),ne("id",pid)))
                .projection(Document.parse("{id:1,name:1,evidence:1,is_demo:1,demo_batch_id:1}"))){
            if(!Room.same(p,src))continue;
            for(String k:doc(src,"evidence").keySet())if(valid.containsKey(k))
                for(var f:rows(doc(src,"evidence"),k))if(reusable(p,f)){
                    list.add(new Document("source",src.get("id")).append("file",f.get("id"))
                            .append("label",src.get("name")+" · "+valid.get(k).get("code")+" · "+f.get("original_name")));
                    if(list.size()==250)return list;
                }
        }
        return list;
    }
    /** A reused file stays marked as edited, and its earlier versions come along. */
    private Document carried(Document src,Document f,String pid){
        if(versions(f).isEmpty())return null;
        var changes=new ArrayList<Document>();
        for(var change:rows(doc(f,"edited"),"changes")){
            var from=doc(change,"file");
            String id=uid().replace("-",""),old=from.getString("filename"),filename=id+old.substring(old.lastIndexOf('.'));
            write(pid,id,filename,read(src,from));
            changes.add(new Document(change).append("file",new Document(from).append("id",id).append("filename",filename)
                    .append("url","/api/uploads/evidence/"+pid+"/"+filename)));
        }
        return new Document("changes",changes);
    }
    @PostMapping("/collaboration/{pid}/reuse/{source}/{fid}")
    Document reuse(@PathVariable String pid,@PathVariable String source,@PathVariable String fid,@RequestAttribute("actor") Actor a){
        var p=target(pid,a);
        var src=store.load(source,a,"client");
        require(!source.equals(pid)&&Room.same(p,src),FORBIDDEN);
        for(var item:criteria(p).entrySet()){
            String key=item.getKey();
            for(var f:rows(doc(src,"evidence"),key))if(fid.equals(f.get("id"))&&reusable(p,f)){
                require(files(p,key).stream().noneMatch(x->fid.equals(x.get("source_file"))),CONFLICT);
                String stage=f.getString("stage"),label=f.getString("document");
                if(stage==null||label==null||!doc(item.getValue(),"documents").getList(stage,String.class,List.of()).contains(label))label=null;
                persistBytes(p,a,f.getString("original_name"),read(src,f),"evidence",key,null,stage,label,new Document(),new Document("kind","Reused evidence").append("criterion",key)
                        .append("actor_id",a.id()).append("actor",a.name()).append("role",a.role()).append("at",now())
                        .append("after",new Document("file",f.get("original_name"))),fid,carried(src,f,pid));
                return new Document("saved",true);
            }
        }
        throw new ResponseStatusException(NOT_FOUND);
    }
}
