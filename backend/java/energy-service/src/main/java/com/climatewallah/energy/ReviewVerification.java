package com.climatewallah.energy;

import com.mongodb.client.MongoDatabase;
import java.util.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class ReviewVerification {
    private final MongoDatabase db;
    ReviewVerification(MongoDatabase db) { this.db=db; }

    @GetMapping("/verify/{rid}")
    Document verify(@PathVariable String rid) {
        try {
            if (!UUID.fromString(rid).toString().equals(rid)) throw new ResponseStatusException(NOT_FOUND);
        } catch (IllegalArgumentException error) { throw new ResponseStatusException(NOT_FOUND); }
        var row=db.getCollection("energy_reviews").find(and(eq("id",rid),ne("status","pending")))
                .projection(new Document("_id",0).append("created_at",1).append("revoked_at",1).append("signature_images",1)).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        var images=row.get("signature_images");
        boolean signed=images instanceof List<?> list && !list.isEmpty() || images instanceof Map<?,?> map && !map.isEmpty();
        return new Document("id",rid).append("issued_at",row.get("created_at"))
                .append("status",row.get("revoked_at")==null ? "issued" : "revoked").append("signature_attached",signed)
                .append("type","ClimateWallah private professional review — not an official BEE certification");
    }
}
