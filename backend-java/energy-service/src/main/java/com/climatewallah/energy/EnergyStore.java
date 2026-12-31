package com.climatewallah.energy;

import com.mongodb.client.*;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@Profile("energy-preview")
class EnergyStore {
    @Bean(destroyMethod="close")
    MongoClient energyClient(@Value("${cw.energy.uri}") String uri) { return com.climatewallah.platform.web.Mongo.open(uri); }

    @Bean
    MongoDatabase energyDatabase(MongoClient client,@Value("${cw.energy.database}") String name) {
        if (!name.matches("cw_energy_preview_[a-z0-9_]{1,24}")) throw new IllegalArgumentException("Preview only");
        var db=client.getDatabase(name);
        for (String coll : new String[]{"buildings","audits","actions","assets","requests","visits","events","reviews","scenarios"}) {
            var rows=db.getCollection("energy_"+coll);
            rows.createIndex(new Document("id",1),new IndexOptions().unique(true));
            if (coll.equals("buildings")) rows.createIndex(new Document("client_id",1).append("name",1));
            if (coll.equals("assets")) rows.createIndex(new Document("audit_id",1).append("tag",1),new IndexOptions().unique(true));
            if (coll.equals("requests") || coll.equals("visits") || coll.equals("actions") || coll.equals("events") || coll.equals("scenarios"))
                rows.createIndex(new Document("audit_id",1).append("created_at",-1));
        }
        db.getCollection("energy_bills").createIndex(new Document("audit_id",1).append("confirmed",1).append("month",1));
        db.getCollection("energy_tariffs").createIndex(new Document("approved",1).append("start",1).append("end",1));
        return db;
    }
}
