package com.climatewallah.platform.web;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.CountOptions;
import io.micrometer.core.instrument.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.bson.Document;
import org.bson.conversions.Bson;

/** Counts records that wait for a person. A slow database gives no number, and never holds up the other metrics. */
public final class OpenWork {
    private static final long KEEP=TimeUnit.SECONDS.toNanos(60);
    private final MongoCollection<Document> rows;
    private final Supplier<Bson> filter;
    private long counted=System.nanoTime()-KEEP;
    private double value;

    private OpenWork(MongoCollection<Document> rows,Supplier<Bson> filter) {
        this.rows=rows.withTimeout(500,TimeUnit.MILLISECONDS);
        this.filter=filter;
    }

    public static void gauge(String name,String tag,String kind,MongoCollection<Document> rows,Supplier<Bson> filter) {
        Gauge.builder(name,new OpenWork(rows,filter),OpenWork::count).tag(tag,kind).strongReference(true)
                .description("Records that need attention, at most 1000").register(Metrics.globalRegistry);
    }

    private synchronized double count() {
        if (System.nanoTime()-counted<KEEP) return value;
        try { value=rows.countDocuments(filter.get(),new CountOptions().limit(1000)); }
        catch (RuntimeException unavailable) { return Double.NaN; }
        counted=System.nanoTime();
        return value;
    }
}
