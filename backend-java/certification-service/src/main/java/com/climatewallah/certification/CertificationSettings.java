package com.climatewallah.certification;

import java.util.*;
import jakarta.servlet.http.*;
import org.bson.Document;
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
final class CertificationSettings {
    private final ProjectStore store;
    CertificationSettings(ProjectStore store) { this.store=store; }

    @ModelAttribute void auth(HttpServletRequest req,HttpServletResponse resp) { store.auth(req,resp); }

    private com.mongodb.client.MongoCollection<Document> types() { return store.db.getCollection("certification_types"); }
    private com.mongodb.client.MongoCollection<Document> templates() { return store.db.getCollection("certification_checklists"); }
    static String normalize(String code) {
        String key=code.strip().replaceAll("[^A-Za-z0-9_-]+","-").replaceAll("^-+|-+$","").toUpperCase(Locale.ROOT);
        require(!key.isEmpty() && key.length()<=60,BAD_REQUEST);
        return key;
    }
    @GetMapping("/admin/portal/certification-types")
    List<Document> programs(@RequestAttribute("actor") Actor a) {
        a.only("admin");
        var rows=types().find().projection(new Document("_id",0)).sort(new Document("display_order",1)).limit(100).into(new ArrayList<>());
        for (var row:rows) row.putIfAbsent("coming_soon",Set.of("WELL","LEED").contains(row.get("code")));
        return rows;
    }
    private Document fields(String code,Document b) {
        require(b.getOrDefault("price_multiplier",1) instanceof Number n && n.doubleValue()>0 && n.doubleValue()<=100,UNPROCESSABLE_ENTITY);
        require(b.getOrDefault("active",true) instanceof Boolean && b.getOrDefault("coming_soon",false) instanceof Boolean
                && b.getOrDefault("display_order",0) instanceof Integer,UNPROCESSABLE_ENTITY);
        var result=new Document("code",normalize(code)).append("name",text(b,"name",1,180))
                .append("price_multiplier",b.getOrDefault("price_multiplier",1)).append("display_order",b.getOrDefault("display_order",0))
                .append("active",b.getOrDefault("active",true)).append("coming_soon",b.getOrDefault("coming_soon",false))
                .append("accent",b.getOrDefault("accent","#27F580")).append("updated_at",now());
        for (var k:List.of("description","full_name")) result.append(k,b.get(k)==null?null:text(b,k,0,5000));
        return result;
    }
    @PostMapping("/admin/portal/certification-types")
    synchronized Document create(@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        a.only("admin");
        var row=fields(text(b,"code",1,60),b).append("id",uid()).append("created_at",now());
        require(types().find(eq("code",row.get("code"))).first()==null,CONFLICT);
        types().insertOne(new Document(row));
        return row;
    }
    @PutMapping("/admin/portal/certification-types/{code}")
    Document edit(@PathVariable String code,@RequestAttribute("actor") Actor a,@RequestBody Document b) {
        a.only("admin");
        var result=types().findOneAndUpdate(eq("code",normalize(code)),new Document("$set",fields(code,b)),
                new com.mongodb.client.model.FindOneAndUpdateOptions().returnDocument(com.mongodb.client.model.ReturnDocument.AFTER));
        require(result!=null,NOT_FOUND);
        result.remove("_id");
        return result;
    }
    @DeleteMapping("/admin/portal/certification-types/{code}")
    Document delete(@PathVariable String code,@RequestAttribute("actor") Actor a) {
        a.only("admin");
        String key=normalize(code);
        if (store.projects.find(eq("certification_type",key)).first()!=null) {
            types().updateOne(eq("code",key),new Document("$set",new Document("active",false).append("updated_at",now())));
            return new Document("message","Certification type archived because projects already use it.");
        }
        types().deleteOne(eq("code",key));
        templates().deleteMany(eq("certification_code",key));
        return new Document("message","Certification type deleted.");
    }

    private Document key(Actor a,String code,String type) {
        a.only("admin");
        require(Set.of("Commercial","Residential","Hotel","Hospital").contains(type),BAD_REQUEST);
        require(types().find(eq("code",normalize(code))).first()!=null,NOT_FOUND);
        return new Document("certification_code",normalize(code)).append("project_type",type);
    }
    @GetMapping("/admin/portal/checklists/{project_type}")
    Document legacy(@PathVariable String project_type,@RequestAttribute("actor") Actor a) {
        return read("IGBC",project_type,a);
    }
    @GetMapping("/admin/portal/checklists/{certification_code}/{project_type}")
    Document read(@PathVariable String certification_code,@PathVariable String project_type,@RequestAttribute("actor") Actor a) {
        var k=key(a,certification_code,project_type);
        var saved=templates().find(k).first();
        if (saved!=null) return pick(saved,"template status version");
        var template=fallback();
        if (!"IGBC".equals(k.get("certification_code")) || !"Commercial".equals(project_type))
            template=new Document(k).append("id",uid()).append("name",k.get("certification_code")+" - "+project_type)
                    .append("occupancy_variants",List.of("owner","tenant")).append("version","1").append("total_max",new Document("owner",100).append("tenant",100))
                    .append("thresholds",template.get("thresholds")).append("categories",List.of());
        return new Document("template",template).append("status","not_configured").append("version",0);
    }

    private static void number(Document d,String field,String label) {
        try {
            double value=Double.parseDouble(String.valueOf(d.get(field)==null || "".equals(d.get(field))?0:d.get(field)));
            require(Double.isFinite(value),BAD_REQUEST,label+" must be a valid number.");
            require(value>=0,BAD_REQUEST,label+" cannot be negative.");
            d.put(field,value);
        } catch (NumberFormatException e) { throw new ResponseStatusException(BAD_REQUEST,label+" must be a valid number."); }
    }
    private static String named(Document row,String field,int max,String reason) {
        require(row.get(field) instanceof String s && !s.isBlank() && s.length()<=max,BAD_REQUEST,reason);
        return row.getString(field).strip();
    }
    private static void validateTemplate(Document t) {
        named(t,"name",240,"Template name is required.");
        var ids=new HashSet<String>();
        var slugs=new HashSet<String>();
        var keys=new HashSet<String>();
        require(!rows(t,"categories").isEmpty(),BAD_REQUEST,"Add at least one certification section.");
        for (var occ:List.of("owner","tenant")) number(doc(t,"total_max"),occ,"Total points");
        for (var c:rows(t,"categories")) {
            named(c,"name",200,"Every section requires a name.");
            String id=named(c,"id",150,"Every section requires a unique ID.");
            require(ids.add(id),BAD_REQUEST,"Every section requires a unique ID.");
            var slug=Objects.toString(c.get("slug"),"").strip();
            require(slugs.add((slug.isEmpty()?id:slug).toLowerCase(Locale.ROOT)),BAD_REQUEST,"Every section requires a unique slug.");
            for (var occ:List.of("owner","tenant")) number(doc(c,"max_points"),occ,"Section points");
            require(!rows(c,"criteria").isEmpty(),BAD_REQUEST,"Every section requires at least one checklist item.");
            for (var row:rows(c,"criteria")) {
                require(row.getOrDefault("mandatory",false) instanceof Boolean,UNPROCESSABLE_ENTITY);
                require(row.getOrDefault("documents",new Document()) instanceof Document,UNPROCESSABLE_ENTITY,"Invalid document guidance.");
                var docs=doc(row,"documents");
                for (String stage:List.of("Precertification","Certification")) {
                    require(docs.getOrDefault(stage,List.of()) instanceof List<?> labels && labels.stream().allMatch(String.class::isInstance),
                            UNPROCESSABLE_ENTITY,"Enter one document per line.");
                    if (docs.containsKey(stage)) docs.put(stage,docs.getList(stage,String.class).stream().map(String::strip).filter(s->!s.isEmpty()).toList());
                }
                String guide=Objects.toString(row.get("guide_id"),"");
                require(guide.isEmpty() || guide.matches("[a-f0-9]{32}"),UNPROCESSABLE_ENTITY,"Invalid PDF reference.");
                String url=Objects.toString(row.get("tutorial_url"),"");
                require(url.isEmpty() || url.matches("https://(?:(?:www[.]|m[.])?youtube[.]com/(?:watch[?]v=|shorts/)|youtu[.]be/)[a-zA-Z0-9_-]{11}(?:[?&]\\S*)?"),
                        UNPROCESSABLE_ENTITY,"Use a YouTube video link or leave the tutorial blank.");
                String key=named(row,"id",200,"Every checklist item requires a unique ID.");
                require(keys.add(key) && !key.startsWith("$") && !key.contains(".") && !key.contains("/"),BAD_REQUEST,"Every checklist item requires a unique ID.");
                named(row,"name",300,"Every checklist item requires a name.");
                number(row,"max_owner","Checklist points");
                number(row,"max_tenant","Checklist points");
            }
        }
    }
    @PutMapping("/admin/portal/checklists/{project_type}")
    Document saveLegacy(@PathVariable String project_type,@RequestAttribute("actor") Actor a,@RequestBody Map<String,Object> payload) {
        return save("IGBC",project_type,a,payload);
    }
    @PutMapping("/admin/portal/checklists/{certification_code}/{project_type}")
    Document save(@PathVariable String certification_code,@PathVariable String project_type,@RequestAttribute("actor") Actor a,
                  @RequestBody Map<String,Object> payload) {
        var k=key(a,certification_code,project_type);
        var template=doc(body(payload),"template");
        template.putAll(k);
        validateTemplate(template);
        var draft=new Document("template",template).append("status","draft").append("updated_at",now()).append("updated_by",a.id());
        templates().updateOne(k,new Document("$set",draft).append("$setOnInsert",new Document("id",uid()).append("created_at",now()).append("version",0)),
                new com.mongodb.client.model.UpdateOptions().upsert(true));
        return pick(draft,"template status");
    }
    @PostMapping("/admin/portal/checklists/{project_type}/publish")
    Document publishLegacy(@PathVariable String project_type,@RequestAttribute("actor") Actor a) {
        return publish("IGBC",project_type,a);
    }
    @PostMapping("/admin/portal/checklists/{certification_code}/{project_type}/publish")
    Document publish(@PathVariable String certification_code,@PathVariable String project_type,@RequestAttribute("actor") Actor a) {
        var row=templates().find(key(a,certification_code,project_type)).first();
        require(row!=null && row.get("template")!=null,NOT_FOUND);
        int version=row.getInteger("version",0)+1;
        var published=doc(row,"template").append("version",String.valueOf(version));
        validateTemplate(published);
        var state=new Document("template",published).append("published_template",published).append("status","published")
                .append("version",version).append("published_at",now()).append("updated_at",now()).append("published_by",a.id());
        require(templates().updateOne(and(eq("_id",row.get("_id")),eq("updated_at",row.get("updated_at")),eq("version",row.get("version"))),
                new Document("$set",state)).getMatchedCount()==1,CONFLICT);
        return pick(state,"template status").append("message","Checklist version "+version+" published.");
    }

    @PostMapping("/admin/portal/checklist-guides")
    Document upload(@RequestAttribute("actor") Actor a,@RequestParam org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        a.only("admin");
        require(file.getSize()<=15*1024*1024 && Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT).endsWith(".pdf"),UNPROCESSABLE_ENTITY,"Choose a valid PDF within the document size limit.");
        var data=file.getBytes();
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(data)) { require(pdf.getNumberOfPages()>0,UNPROCESSABLE_ENTITY,"Choose a valid PDF within the document size limit."); }
        // The administrator may attach a protected document of the authority. Its reader is asked for the password.
        catch(org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException locked) { }
        catch(java.io.IOException e) { throw new ResponseStatusException(UNPROCESSABLE_ENTITY,"Choose a valid PDF within the document size limit."); }
        String id=uid().replace("-","");
        com.mongodb.client.gridfs.GridFSBuckets.create(store.db,"checklist_guides").uploadFromStream(id,new java.io.ByteArrayInputStream(data),
                new com.mongodb.client.gridfs.model.GridFSUploadOptions().metadata(new Document("uploaded_by",a.id())));
        return new Document("guide_id",id);
    }
    /** A project keeps its guidelines after the checklist has changed, also for the people the owner works with. */
    private boolean shared(String guide,Actor a) {
        for (var p:store.projects.find(and(ne("status","deleted"),eq("template_snapshot.categories.criteria.guide_id",guide),
                elemMatch("members",and(eq("id",a.id()),eq("accepted",true)))))) if (Room.live(store,p,Room.findMember(p,a.id()))) return true;
        return false;
    }
    @GetMapping("/checklist-guides/{guide_id}")
    org.springframework.http.ResponseEntity<byte[]> guide(@PathVariable String guide_id,@RequestAttribute("actor") Actor a) {
        a.only("admin","reviewer","client");
        require(guide_id.matches("[a-f0-9]{32}"),NOT_FOUND);
        if (!a.role().equals("admin")) require(templates().find(eq("published_template.categories.criteria.guide_id",guide_id)).first()!=null ||
                store.projects.find(and(eq(a.role()+"_id",a.id()),ne("status","deleted"),eq("template_snapshot.categories.criteria.guide_id",guide_id))).first()!=null || shared(guide_id,a),NOT_FOUND);
        var bucket=com.mongodb.client.gridfs.GridFSBuckets.create(store.db,"checklist_guides");
        var file=bucket.find(eq("filename",guide_id)).first();
        require(file!=null && file.getLength()<=15*1024*1024,NOT_FOUND);
        var out=new java.io.ByteArrayOutputStream();
        bucket.downloadToStream(file.getObjectId(),out);
        return org.springframework.http.ResponseEntity.ok().header("Content-Type","application/pdf")
                .header("Content-Security-Policy","sandbox").header("X-Content-Type-Options","nosniff")
                .header("Content-Disposition","inline; filename=guideline.pdf").body(out.toByteArray());
    }
}
