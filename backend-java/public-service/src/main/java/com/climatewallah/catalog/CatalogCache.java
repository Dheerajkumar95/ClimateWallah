package com.climatewallah.catalog;

import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("rehearsal")
final class CatalogCache implements AutoCloseable {
    private final RedisClient client;
    private final String key;
    private volatile StatefulRedisConnection<String,String> connection;
    private volatile long retryAt;

    CatalogCache(@Value("${cw.catalog.redis:}") String uri, @Value("${cw.catalog.database}") String db) {
        key = "cw:catalog:v2:" + db + ":active-services";
        if (uri.isBlank()) {
            client = null;
        } else {
            var redis = RedisURI.create(uri);
            redis.setTimeout(Duration.ofMillis(300));
            client = RedisClient.create(redis);
            client.setOptions(ClientOptions.builder()
                    .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(300)).build())
                    .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build());
        }
    }

    private synchronized StatefulRedisConnection<String,String> connected() {
        if (connection == null) connection = client.connect();
        return connection;
    }

    List<Document> services(Supplier<List<Document>> source) {
        if (client == null || System.currentTimeMillis() < retryAt) return source.get();
        try {
            String hit = connected().sync().get(key);
            if (hit != null) {
                var rows = Document.parse(hit).getList("items", Document.class);
                if (cacheable(rows)) return rows;
                connected().sync().del(key);
            }
        } catch (RuntimeException unavailable) {
            retryAt = System.currentTimeMillis() + 5000;
            return source.get();
        }
        List<Document> rows = source.get();
        if (!cacheable(rows)) return rows;
        try {
            String encoded = new Document("items",rows).toJson();
            if (encoded.length() <= 262144) connected().sync().setex(key,30,encoded);
        } catch (RuntimeException unavailable) {
            retryAt = System.currentTimeMillis() + 5000;
        }
        return rows;
    }

    static boolean cacheable(List<Document> rows) {
        return rows != null && rows.size() <= 100 && rows.stream().allMatch(row ->
                row != null && Boolean.TRUE.equals(row.get("active")) && !row.containsKey("_id"));
    }

    void invalidate() {
        if (client == null) return;
        try {
            connected().sync().del(key);
        } catch (RedisException unavailable) {
            // The database write has committed. Bypass old cache entries until expiry.
            retryAt = System.currentTimeMillis() + 31000;
        }
    }

    @Override public void close() {
        if (connection != null) connection.close();
        if (client != null) client.shutdown();
    }
}
