package com.climatewallah.identity;

import com.climatewallah.platform.web.WebFoundation;
import com.mongodb.client.*;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.*;
import java.time.Clock;
import java.util.concurrent.TimeUnit;

@SpringBootApplication
@Import(WebFoundation.class)
public class IdentityApplication {
    public static void main(String[] args) {
        SpringApplication.run(IdentityApplication.class, args);
    }

    @Bean Clock clock() { return Clock.systemUTC(); }

    @Bean(destroyMethod="close")
    MongoClient identityClient(@Value("${cw.identity.uri}") String uri) {
        var config = com.mongodb.MongoClientSettings.builder()
                .applyConnectionString(new com.mongodb.ConnectionString(uri))
                .writeConcern(com.mongodb.WriteConcern.MAJORITY)
                .readPreference(com.mongodb.ReadPreference.primary()).build();
        return MongoClients.create(config);
    }

    @Bean
    MongoDatabase identityDatabase(MongoClient client, @Value("${cw.identity.database}") String name) {
        if (!name.matches("cw_identity_preview_[a-z0-9_]{1,30}")) throw new IllegalArgumentException("Preview only");
        var db = client.getDatabase(name);
        for (String collection : new String[]{"auth_sessions", "login_attempts"}) {
            db.getCollection(collection).createIndex(new Document("expires", 1),
                    new IndexOptions().expireAfter(0L, TimeUnit.SECONDS));
        }
        db.getCollection("auth_sessions").createIndex(new Document("uid", 1).append("role", 1));
        db.getCollection("users").createIndex(new Document("role", 1).append("created_at", 1));
        return db;
    }
}
