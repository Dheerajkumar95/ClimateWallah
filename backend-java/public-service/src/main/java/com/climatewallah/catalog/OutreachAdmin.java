package com.climatewallah.catalog;

import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.eq;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api/admin")
final class OutreachAdmin {
    private final MongoDatabase db;
    private final ContentGuard guard;

    OutreachAdmin(MongoDatabase db, ContentGuard guard) {
        if (!db.getName().startsWith("cw_public_preview_")) throw new IllegalArgumentException("Preview only");
        this.db=db;
        this.guard=guard;
        for (String name : List.of("leads","enquiries","bookings","assessment_results","certification_results")) {
            var rows = db.getCollection(name);
            rows.createIndex(new Document("created_at",-1).append("_id",-1));
            if (!name.endsWith("_results")) {
                rows.createIndex(new Document("id",1),new IndexOptions().unique(true));
                rows.createIndex(new Document("status",1).append("created_at",-1).append("_id",-1));
            }
        }
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) { guard.authorize(request,response); }

    private Document page(String name,int page,int limit,String status,String source,String search) {
        if (page<1 || limit<1 || limit>250 || (long)(page-1)*limit>Integer.MAX_VALUE)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var rows = db.getCollection(name);
        var query = new Document();
        if (status!=null && !status.isEmpty() && !"All".equals(status)) query.put("status",status);
        if (source!=null && !source.isEmpty() && !"All".equals(source)) query.put("source",source);
        if (search!=null && !search.isEmpty()) {
            if (search.length()>160) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            var pattern = Pattern.compile(Pattern.quote(search),Pattern.CASE_INSENSITIVE);
            var fields = new ArrayList<>(List.of("name","email","company"));
            if ("enquiries".equals(name)) fields.add("subject");
            query.put("$or",fields.stream().map(key -> new Document(key,pattern)).toList());
        }
        var items = rows.find(query).projection(new Document("_id",0)).sort(new Document("created_at",-1).append("_id",-1))
                .skip((page-1)*limit).limit(limit).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
        long total = rows.countDocuments(query,new CountOptions().maxTime(3,TimeUnit.SECONDS));
        var result = new Document("items",items).append("total",total);
        if ("leads".equals(name) || "enquiries".equals(name)) result.append("page",page).append("limit",limit);
        if ("leads".equals(name)) {
            var sources = new TreeSet<String>();
            rows.distinct("source",String.class).maxTime(3,TimeUnit.SECONDS).forEach(s -> { if (s!=null) sources.add(s); });
            result.append("sources",sources);
        }
        return result;
    }

    @GetMapping("/leads")
    Document leads(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="25") int limit,
                   @RequestParam(required=false) String status,@RequestParam(required=false) String source,
                   @RequestParam(required=false) String search) {
        return page("leads",page,limit,status,source,search);
    }

    @GetMapping("/bookings")
    Document bookings(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int limit,
                      @RequestParam(required=false) String status,@RequestParam(required=false) String search) {
        return page("bookings",page,limit,status,null,search);
    }

    @GetMapping("/enquiries")
    Document enquiries(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int limit,
                       @RequestParam(required=false) String status,@RequestParam(required=false) String search) {
        return page("enquiries",page,limit,status,null,search);
    }

    @GetMapping("/assessment-results")
    Document assessments(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int limit) {
        return page("assessment_results",page,limit,null,null,null);
    }

    @GetMapping("/certification-results")
    Document certifications(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int limit) {
        return page("certification_results",page,limit,null,null,null);
    }

    private Document update(String name,String id,Map<String,Object> body) {
        var changes = new Document();
        for (var field : body.entrySet()) {
            var key = field.getKey();
            if (!Set.of("status","admin_note").contains(key) && !("leads".equals(name) && "follow_up_date".equals(key)))
                throw new ResponseStatusException(BAD_REQUEST);
            if (field.getValue()==null) continue;
            if (!(field.getValue() instanceof String text) || text.length()>10000)
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            changes.put(key,text);
        }
        if (changes.isEmpty()) throw new ResponseStatusException(BAD_REQUEST);
        var row = db.getCollection(name).findOneAndUpdate(eq("id",id),new Document("$set",changes),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).projection(new Document("_id",0)));
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        return row;
    }

    private Map<String,String> delete(String name,String id) {
        db.getCollection(name).deleteOne(eq("id",id));
        return Map.of("message","Deleted");
    }

    @PatchMapping("/leads/{lid}")
    Document lead(@PathVariable String lid,@RequestBody Map<String,Object> body) { return update("leads",lid,body); }

    @PatchMapping("/bookings/{bid}")
    Document booking(@PathVariable String bid,@RequestBody Map<String,Object> body) { return update("bookings",bid,body); }

    @PatchMapping("/enquiries/{eid}")
    Document enquiry(@PathVariable String eid,@RequestBody Map<String,Object> body) { return update("enquiries",eid,body); }

    @DeleteMapping("/leads/{lid}")
    Map<String,String> deleteLead(@PathVariable String lid) { return delete("leads",lid); }

    @DeleteMapping("/bookings/{bid}")
    Map<String,String> deleteBooking(@PathVariable String bid) { return delete("bookings",bid); }

    @DeleteMapping("/enquiries/{eid}")
    Map<String,String> deleteEnquiry(@PathVariable String eid) { return delete("enquiries",eid); }

    @GetMapping("/enquiries/{eid}")
    Document enquiryById(@PathVariable String eid) {
        var rows=db.getCollection("enquiries");
        var changed=rows.findOneAndUpdate(new Document("id",eid).append("status","New"),Updates.set("status","Read"),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).projection(new Document("_id",0)));
        if (changed!=null) return changed;
        var current=rows.find(eq("id",eid)).projection(new Document("_id",0)).first();
        if (current==null) throw new ResponseStatusException(NOT_FOUND);
        return current;
    }

    private static String csv(Object raw) {
        String value=Objects.toString(raw,"");
        String trimmed=value.stripLeading();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0))>=0) value="'"+value;
        return "\""+value.replace("\"","\"\"")+"\"";
    }

    private void export(String name,String fields,HttpServletResponse response) throws java.io.IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition","attachment; filename="+name+".csv");
        response.setHeader("Cache-Control","no-store");
        response.setHeader("X-Content-Type-Options","nosniff");
        var columns=fields.split(",");
        var output=response.getWriter();
        output.write(fields+"\r\n");
        try (var rows=db.getCollection(name).find().projection(Projections.fields(Projections.include(columns),Projections.excludeId()))
                .sort(new Document("created_at",-1).append("_id",-1)).limit(10000).batchSize(250).iterator()) {
            while (rows.hasNext()) {
                var item=rows.next();
                var line=new StringJoiner(",");
                for (String key:columns) line.add(csv(item.get(key)));
                output.write(line+"\r\n");
            }
        }
    }

    @GetMapping("/leads/export")
    void leadsCsv(HttpServletResponse response) throws java.io.IOException {
        export("leads","created_at,name,company,email,phone,source,interested_service,status,follow_up_date,admin_note,message",response);
    }

    @GetMapping("/enquiries/export")
    void enquiriesCsv(HttpServletResponse response) throws java.io.IOException {
        export("enquiries","created_at,name,email,phone,company,subject,service_of_interest,source_page,status,admin_note,message",response);
    }

    @GetMapping("/legal")
    List<Document> legal() {
        return db.getCollection("legal_pages").find().projection(new Document("_id",0)).limit(50).into(new ArrayList<>());
    }

    @PutMapping("/legal/{slug}")
    Document updatePage(@PathVariable String slug,@RequestBody Map<String,Object> changes) {
        var update=new Document("updated_at",java.time.Instant.now().toString());
        changes.forEach((key,value)->{
            if (Set.of("_id","updated_at","slug","id").contains(key)) return;
            if (!key.matches("[a-zA-Z][a-zA-Z0-9_]{0,60}") || value instanceof Map<?,?> || value instanceof List<?>)
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            update.put(key,value);
        });
        var result=db.getCollection("legal_pages").findOneAndUpdate(eq("slug",slug),new Document("$set",update),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).projection(new Document("_id",0)));
        if (result==null) throw new ResponseStatusException(NOT_FOUND);
        return result;
    }

    @GetMapping("/capability-profile")
    Document capability() {
        var record=db.getCollection("documents").find(eq("id","capability")).projection(new Document("_id",0)).first();
        return record==null?new Document():record;
    }

    @GetMapping("/dashboard")
    Document dashboard(HttpServletRequest request) {
        var defaults=new Document("density","comfortable").append("hidden",List.of()).append("order",List.of());
        var result=new Document("preferences",Objects.requireNonNullElse(request.getAttribute("preferences"),defaults));
        for (var name:List.of("projects","services","public_staff","blog_posts","enquiries","leads","bookings","industries","resources")) {
            var rows=db.getCollection(name);
            String label=switch(name) { case "blog_posts" -> "blogs"; case "public_staff" -> "team"; default -> name; };
            result.put("total_"+label,rows.countDocuments());
            if (Set.of("enquiries","leads","bookings").contains(name)) result.put("new_"+name,rows.countDocuments(eq("status","New")));
        }
        result.append("published_projects",db.getCollection("projects").countDocuments(eq("status","published")))
                .append("draft_blogs",db.getCollection("blog_posts").countDocuments(eq("status","draft")))
                .append("follow_up_leads",db.getCollection("leads").countDocuments(eq("status","Follow-up")));
        for (String name:List.of("assessment","certification"))
            result.put(name+"_completions",db.getCollection(name+"_results").countDocuments());
        var resources=db.getCollection("resources");
        var count=resources.aggregate(List.of(Aggregates.group(null,Accumulators.sum("total","$download_count")))).first();
        result.put("resource_downloads",count==null?0:count.get("total"));
        result.put("most_downloaded",resources.find().projection(new Document("title",1).append("download_count",1).append("_id",0))
                .sort(new Document("download_count",-1)).limit(5).into(new ArrayList<>()));
        result.put("recent_enquiries",db.getCollection("enquiries").find().projection(new Document("_id",0))
                .sort(new Document("created_at",-1)).limit(5).into(new ArrayList<>()));
        return result;
    }

}
