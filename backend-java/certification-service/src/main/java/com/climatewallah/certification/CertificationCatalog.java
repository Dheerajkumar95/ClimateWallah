package com.climatewallah.certification;

import com.mongodb.client.MongoDatabase;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
@Profile("project-preview")
@RequestMapping("/api/public")
final class CertificationCatalog {
    private final MongoDatabase db;

    CertificationCatalog(MongoDatabase db) { this.db = db; }

    @GetMapping("/certification-types")
    List<Document> list() { return load(eq("active",true),100); }

    @GetMapping("/certification-types/{code}")
    Document type(@PathVariable String code) {
        var key = code.strip().replaceAll("[^A-Za-z0-9_-]+","-").replaceAll("^-+|-+$","").toUpperCase(Locale.ROOT);
        if (key.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        var rows = load(and(eq("active",true),eq("code",key)),1);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        return rows.getFirst();
    }

    private List<Document> load(Bson filter,int limit) {
        var rows = db.getCollection("certification_types").find(filter)
                .projection(new Document("_id",0).append("created_by",0).append("updated_by",0))
                .sort(new Document("display_order",1)).limit(limit).maxTime(3,TimeUnit.SECONDS).into(new ArrayList<>());
        if (rows.isEmpty()) return rows;
        Map<String,Set<String>> groups = new HashMap<>();
        for (var row : rows) groups.put(row.getString("code"),new TreeSet<>());
        // Read only published code/type pairs in one query across all selected programs.
        db.getCollection("certification_checklists")
                .find(and(in("certification_code",groups.keySet()),or(eq("status","published"),exists("published_template",true))))
                .projection(new Document("_id",0).append("certification_code",1).append("project_type",1))
                .maxTime(3,TimeUnit.SECONDS).forEach(item -> {
                    var types = groups.get(item.get("certification_code"));
                    if (types != null && item.get("project_type") instanceof String type) types.add(type);
                });
        for (var row : rows) {
            var code = row.getString("code");
            row.putIfAbsent("coming_soon","WELL".equals(code) || "LEED".equals(code));
            row.put("configured_project_types",List.copyOf(groups.get(code)));
        }
        return rows;
    }
}
