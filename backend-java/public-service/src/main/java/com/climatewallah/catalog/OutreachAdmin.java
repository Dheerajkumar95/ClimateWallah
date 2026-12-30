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
}
