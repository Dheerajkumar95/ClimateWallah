package com.climatewallah.catalog;

import com.mongodb.client.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("content-preview & rehearsal")
@RequestMapping("/api/tools/ghg")
final class GhgCalculator {
    private final ContentGuard guard;
    private final PublicQuota quota;
    private final MongoCollection<Document> history;
    private final Document factors;
    private final Map<String,Document> activities=new HashMap<>();

    GhgCalculator(ContentGuard guard,MongoDatabase db,PublicQuota quota) throws IOException {
        this.quota=quota;
        this.guard=guard;
        history=db.getCollection("ghg_calculations");
        history.createIndex(new Document("created_at",-1).append("id",-1));
        try (var file=new ClassPathResource("ghg-factors.json").getInputStream()) {
            factors=Document.parse(new String(file.readAllBytes(),StandardCharsets.UTF_8));
        }
        for (var scope:factors.getList("scopes",Document.class)) {
            for (var activity:scope.getList("activities",Document.class)) {
                var record=new Document(activity).append("scope",scope.get("id"));
                if (activities.putIfAbsent(activity.getString("id"),record)!=null)
                    throw new IllegalStateException("Duplicate activity");
            }
        }
    }

    @GetMapping("/factors")
    Document factors() { return factors; }

    private static double rounded(double n,int places) {
        if (!Double.isFinite(n)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return new BigDecimal(n).setScale(places,RoundingMode.HALF_EVEN).doubleValue();
    }

    private static void totals(Document result,double kg) {
        result.put("total_kg",rounded(kg,3));
        result.put("total_t",rounded(kg/1000,4));
    }

    @PostMapping("/calculate")
    Document calculate(@RequestBody Map<String,Object> body,HttpServletRequest request,HttpServletResponse response) {
        quota.take(request);
        response.setHeader("Cache-Control","no-store");
        if (!(body.getOrDefault("entries",Map.of()) instanceof Map<?,?> entries))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var result=new Document("id",UUID.randomUUID().toString());
        for (var key:List.of("organization","name","email","reporting_period")) {
            Object raw=body.get(key);
            if (raw!=null && !(raw instanceof String text && text.length()<=1000)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            var value=Objects.toString(raw,"");
            result.put(key,key.equals("email")?value.toLowerCase(Locale.ROOT):value);
        }
        var scopes=new LinkedHashMap<String,Document>();
        for (var scope:factors.getList("scopes",Document.class))
            scopes.put(scope.getString("id"),new Document("id",scope.get("id")).append("name",scope.get("name"))
                    .append("items",new ArrayList<Document>()).append("total_kg",0d));
        double total=0;
        for (var entry:entries.entrySet()) {
            var activity=activities.get(entry.getKey());
            if (activity==null || entry.getValue()==null) continue;
            double quantity;
            try { quantity=Double.parseDouble(entry.getValue().toString()); }
            catch (NumberFormatException ex) { continue; }
            if (!Double.isFinite(quantity) || quantity<=0) continue;
            var kg=rounded(quantity*((Number)activity.get("factor")).doubleValue(),3);
            var scope=scopes.get(activity.get("scope"));
            var item=new Document(activity);
            item.remove("scope");
            scope.getList("items",Document.class).add(item.append("quantity",quantity).append("emissions_kg",kg));
            scope.put("total_kg",scope.getDouble("total_kg")+kg);
            total+=kg;
        }
        for (var scope:scopes.values()) {
            var kg=rounded(scope.getDouble("total_kg"),3);
            totals(scope,kg);
        }
        totals(result,total);
        result.append("scopes",List.copyOf(scopes.values())).append("source",factors.get("source")).append("created_at",Instant.now().toString());
        history.insertOne(new Document(result));
        return result;
    }

    @GetMapping("/admin/calculations")
    Document list(HttpServletRequest request,HttpServletResponse response,@RequestParam(defaultValue="1") int page,
                  @RequestParam(defaultValue="50") int limit) {
        guard.authorize(request,response);
        if (page<1 || limit<1 || limit>200 || (page-1L)*limit>Integer.MAX_VALUE) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var items=history.find().projection(new Document("_id",0)).sort(new Document("created_at",-1).append("id",-1))
                .skip((page-1)*limit).limit(limit).maxTime(5,TimeUnit.SECONDS).into(new ArrayList<>());
        return new Document("items",items).append("total",history.countDocuments());
    }
}
