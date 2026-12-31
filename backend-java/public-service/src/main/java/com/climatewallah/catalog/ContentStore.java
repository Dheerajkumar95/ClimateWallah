package com.climatewallah.catalog;

import com.mongodb.MongoException;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("content-preview & rehearsal")
final class ContentStore {
    static final Set<String> SLUGS = Set.of("services","projects","blog_posts","industries","resources","events");
    static final Map<String,String> SINGLE = Map.of("website_settings","settings","homepage","homepage",
            "about","about","seo_settings","seo");
    private static final Set<String> STAFF_FIELDS = Set.of("name","designation","credentials","biography",
            "profile_image","linkedin_url","display_order","active");
    private final MongoDatabase db;
    private final CatalogCache cache;

    ContentStore(MongoDatabase db, CatalogCache cache) {
        if (!db.getName().startsWith("cw_public_preview_")) throw new IllegalArgumentException("Preview writes only");
        this.db = db;
        this.cache = cache;
        for (var name : ContentAdmin.COLLECTIONS) {
            var rows = collection(name);
            rows.createIndex(new Document("id",1), new IndexOptions().unique(true));
            rows.createIndex(new Document("display_order",1));
            if (SLUGS.contains(name)) rows.createIndex(new Document("slug",1),
                    new IndexOptions().unique(true).sparse(true));
        }
        for (var name : SINGLE.keySet())
            collection(name).createIndex(new Document("id",1), new IndexOptions().unique(true));
    }

    private MongoCollection<Document> collection(String name) {
        if (!ContentAdmin.COLLECTIONS.contains(name) && !SINGLE.containsKey(name))
            throw new ResponseStatusException(NOT_FOUND);
        return db.getCollection("team_members".equals(name) ? "public_staff" : name);
    }

    List<Document> list(String name, String search) {
        var filter = new Document();
        if (search != null && !search.isEmpty()) {
            if (search.length()>160) throw new ResponseStatusException(BAD_REQUEST);
            var pattern = Pattern.compile(Pattern.quote(search),Pattern.CASE_INSENSITIVE);
            filter.put("$or",List.of(new Document("title",pattern),new Document("name",pattern)));
        }
        return collection(name).find(filter).projection(new Document("_id",0)).sort(new Document("display_order",1))
                .maxTime(3,TimeUnit.SECONDS).limit(1000).into(new ArrayList<>());
    }

    Document get(String name, String id) {
        var row = collection(name).find(eq("id",id)).projection(new Document("_id",0)).maxTime(3,TimeUnit.SECONDS).first();
        if (row == null && SINGLE.containsKey(name)) return new Document();
        if (row == null) throw new ResponseStatusException(NOT_FOUND);
        return row;
    }

    static void validate(Object value, int depth) {
        if (depth > 20) throw new ResponseStatusException(BAD_REQUEST);
        if (value instanceof Map<?,?> map) {
            for (var entry : map.entrySet()) {
                String key = entry.getKey().toString();
                if (key.isBlank() || key.startsWith("$") || key.contains(".") || key.indexOf(0)>=0)
                    throw new ResponseStatusException(BAD_REQUEST);
                validate(entry.getValue(),depth+1);
            }
        } else if (value instanceof List<?> list) {
            for (var item : list) validate(item,depth+1);
        }
    }

    private static Document payload(String name, Map<String,Object> input) {
        validate(input,0);
        var row = new Document(input);
        for (String field : List.of("_id","id","created_at","created_by","updated_by","updated_at")) row.remove(field);
        if (name.equals("team_members") && !STAFF_FIELDS.containsAll(row.keySet())) throw new ResponseStatusException(BAD_REQUEST);
        return row;
    }

    private void changed(String name) {
        if (name.equals("services")) cache.invalidate();
    }

    private static String slug(Object input) {
        String base = Normalizer.normalize(Objects.toString(input,""),Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+","-").replaceAll("^-|-$","");
        return base.isEmpty() ? UUID.randomUUID().toString().substring(0,8) : base;
    }

    Document save(String name, String id, Map<String,Object> input, String actor) {
        var rows = collection(name);
        var row = payload(name,input);
        boolean create = id == null;
        String now = Instant.now().toString();
        row.put("updated_at",now);
        if (create) {
            row.append("id",UUID.randomUUID().toString()).append("created_by",actor).append("created_at",now);
            if (!row.containsKey("display_order")) {
                var last = rows.find().projection(new Document("display_order",1)).sort(new Document("display_order",-1)).first();
                row.put("display_order",last!=null && last.get("display_order") instanceof Number n ? n.longValue()+1 : 0);
            }
        } else row.put("updated_by",actor);
        String base = SLUGS.contains(name) && (create || row.containsKey("slug"))
                ? slug(Objects.toString(row.get("slug"),"").isBlank() ? row.get("title") : row.get("slug")) : null;
        for (int attempt=1; attempt<=32; attempt++) {
            if (base != null) row.put("slug",attempt==1 ? base : base+"-"+attempt);
            try {
                if (create) {
                    rows.insertOne(row);
                    row.remove("_id");
                } else {
                    row = rows.findOneAndUpdate(eq("id",id),new Document("$set",row),
                            new FindOneAndUpdateOptions().upsert(SINGLE.containsKey(name))
                                    .projection(new Document("_id",0)).returnDocument(ReturnDocument.AFTER));
                    if (row == null) throw new ResponseStatusException(NOT_FOUND);
                }
                changed(name);
                return row;
            } catch (MongoException error) {
                if (error.getCode()!=11000) throw error;
                if (base == null) throw new ResponseStatusException(CONFLICT);
            }
        }
        throw new ResponseStatusException(CONFLICT);
    }

    void delete(String name, String id) {
        collection(name).deleteOne(eq("id",id));
        changed(name);
    }

    void reorder(String name, List<String> ids) {
        if (ids == null || ids.size()>1000 || ids.stream().anyMatch(i -> i==null || i.isBlank())
                || new HashSet<>(ids).size()!=ids.size()) throw new ResponseStatusException(BAD_REQUEST);
        List<WriteModel<Document>> updates = new ArrayList<>();
        for (int i=0; i<ids.size(); i++) updates.add(new UpdateOneModel<>(eq("id",ids.get(i)),
                new Document("$set",new Document("display_order",i))));
        if (!updates.isEmpty()) collection(name).bulkWrite(updates);
        changed(name);
    }
}
