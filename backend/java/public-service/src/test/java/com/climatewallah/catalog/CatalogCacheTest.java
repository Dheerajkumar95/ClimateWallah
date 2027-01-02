package com.climatewallah.catalog;

import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

class CatalogCacheTest {
    @Test void disabledAndUnavailableUseSource() {
        for (String uri : List.of("", "redis://127.0.0.1:1")) {
            try (var cache = new CatalogCache(uri, "preview")) {
                var rows = List.of(new Document("active",true));
                assertSame(rows,cache.services(() -> rows));
                assertSame(rows,cache.services(() -> rows));
            }
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="CW_TEST_JOBS",matches="true")
    void hitsInvalidationAndIsolation() {
        String db = "test_" + UUID.randomUUID();
        try (var first = new CatalogCache("redis://127.0.0.1:6379",db);
             var second = new CatalogCache("redis://127.0.0.1:6379",db+"b")) {
            var rows = List.of(new Document("title","audit").append("active",true));
            first.services(() -> rows);
            assertEquals(rows,first.services(() -> fail("cache miss")));
            assertTrue(second.services(List::of).isEmpty());
            first.invalidate();
            assertTrue(first.services(List::of).isEmpty());
            first.invalidate();
            second.invalidate();
        }
    }

    @Test void invalidCacheEntriesCannotBecomeHits() {
        assertFalse(CatalogCache.cacheable(null));
        assertFalse(CatalogCache.cacheable(List.of(new Document("active",false))));
        assertFalse(CatalogCache.cacheable(List.of(new Document("active",true).append("_id",1))));
        assertFalse(CatalogCache.cacheable(Collections.nCopies(101,new Document("active",true))));
        assertTrue(CatalogCache.cacheable(List.of(new Document("active",true))));
    }

}
