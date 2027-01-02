package com.climatewallah.migration;

import com.mongodb.client.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.IntStream;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class AuditArchiveTest {
    private static final Instant NOW=Instant.parse("2026-12-31T10:00:00Z");
    @TempDir Path folder;

    private List<Path> files(String end) throws Exception {
        try (var all=Files.list(folder)) { return all.filter(p -> p.toString().endsWith(end)).sorted().toList(); }
    }

    @Test void oldRecordsLeaveOnlyAfterTheFileIsProven() throws Exception {
        try (var client=MongoClients.create("mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"))) {
            var db=client.getDatabase("cw_archive_t"+UUID.randomUUID().toString().substring(0,8));
            var rows=db.getCollection("audit_logs");
            try {
                rows.insertMany(IntStream.range(0,1200).mapToObj(n -> new Document("id","old"+n).append("created_at","2024-03-0"+(1+n%9)+"T08:00:00+00:00")
                        .append("summary","₹ "+n).append("metadata",new Document("amount",(long)n).append("share",n/7d).append("list",List.of(1,"x")))).toList());
                rows.insertMany(List.of(new Document("id","border").append("created_at","2025-11-26T00:00:00+00:00"),
                        new Document("id","new").append("created_at","2026-12-30T00:00:00+00:00"),new Document("id","undated")));
                assertThrows(IllegalArgumentException.class,() -> AuditArchive.run(db,folder,30,true,NOW));
                assertThrows(IllegalArgumentException.class,() -> AuditArchive.run(db,folder.resolve("missing"),400,true,NOW));

                assertTrue(AuditArchive.run(db,folder,400,false,NOW).endsWith("(nothing removed)"));
                assertEquals(1203,rows.countDocuments());
                var file=files(".gz").getFirst();
                var digest=Files.readString(files(".sha256").getFirst()).substring(0,64);
                // A second run in the same second must not overwrite the first file.
                assertThrows(FileAlreadyExistsException.class,() -> AuditArchive.run(db,folder,400,true,NOW));
                assertEquals(1203,rows.countDocuments());

                // A record that changed after the export, and a damaged file, stop the removal.
                rows.updateOne(new Document("id","old5"),new Document("$set",new Document("summary","changed")));
                assertThrows(IllegalStateException.class,() -> AuditArchive.verify(rows,file,digest));
                rows.updateOne(new Document("id","old5"),new Document("$set",new Document("summary","₹ 5")));
                assertEquals(1200,AuditArchive.verify(rows,file,digest).size());
                assertThrows(IllegalStateException.class,() -> AuditArchive.verify(rows,file,"0".repeat(64)));

                assertTrue(AuditArchive.run(db,folder,400,true,NOW.plusSeconds(60)).endsWith("and removed 1200"));
                assertEquals(Set.of("border","new","undated"),new HashSet<>(rows.distinct("id",String.class)
                        .filter(new Document("action",new Document("$ne","audit.archived"))).into(new ArrayList<>())));
                assertEquals(1200L,rows.find(new Document("action","audit.archived")).first().get("metadata",Document.class).get("records"));
                assertTrue(AuditArchive.run(db,folder,400,true,NOW.plusSeconds(120)).startsWith("NOTHING"));
            } finally { db.drop(); }
        }
    }
}
