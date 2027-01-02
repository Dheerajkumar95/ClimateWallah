package com.climatewallah.migration;

import com.mongodb.client.*;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.bson.RawBsonDocument;

import java.util.*;

public final class Migration {
    enum Mode { PLAN, RECONCILE, SEALS, RESEAL, ARCHIVE, COPY, VERIFY, IMPORT, CHECK, RETURN }

    public static void main(String[] args) {
        try {
            Mode mode = args.length == 0 ? Mode.PLAN : Mode.valueOf(args[0]);
            if (args.length > 1) throw new IllegalArgumentException();
            java.util.logging.Logger.getLogger("org.mongodb.driver").setLevel(java.util.logging.Level.OFF);
            String run = System.getenv().getOrDefault("CW_STAGE_RUN", "");
            String source = Objects.requireNonNull(System.getenv("CW_SNAPSHOT_DB"));
            if (!source.matches("[a-zA-Z0-9_-]+") || Set.of("admin", "local", "config").contains(source)) {
                throw new IllegalArgumentException();
            }
            var settings = com.mongodb.MongoClientSettings.builder()
                    .applyConnectionString(new com.mongodb.ConnectionString(Objects.requireNonNull(System.getenv("CW_SNAPSHOT_URI"))))
                    .writeConcern(com.mongodb.WriteConcern.MAJORITY.withJournal(true)).readPreference(com.mongodb.ReadPreference.primary()).build();
            try (var client = MongoClients.create(settings)) {
                if (mode == Mode.SEALS || mode == Mode.RESEAL) {
                    var work = new Sealed(System.getenv("CW_LEGACY_DATA_KEY"), System.getenv("CW_PAY_PREVIEW_KEY"));
                    System.out.println(work.profiles(client.getDatabase(source), mode == Mode.SEALS ? null : client.getDatabase(sealStage(run))));
                    return;
                }
                if (mode == Mode.ARCHIVE) {
                    System.out.println(AuditArchive.run(client.getDatabase(source), java.nio.file.Path.of(System.getenv("CW_ARCHIVE_DIR")),
                            Integer.parseInt(System.getenv("CW_AUDIT_KEEP_DAYS")), "yes".equals(System.getenv("CW_ARCHIVE_REMOVE")), java.time.Instant.now()));
                    return;
                }
                if (mode == Mode.IMPORT || mode == Mode.CHECK || mode == Mode.RETURN) {
                    // The keys are needed only when a payout profile exists.
                    var work = new Release(client, source, run, new java.util.function.Supplier<>() {
                        private Sealed keys;
                        public Sealed get() { return keys == null ? keys = new Sealed(System.getenv("CW_LEGACY_DATA_KEY"), System.getenv("CW_PAY_PREVIEW_KEY")) : keys; }
                    });
                    var ignored = new TreeSet<>(Arrays.asList(System.getenv().getOrDefault("CW_IGNORE_COLLECTIONS", "").split("[, ]+")));
                    // Codes and limits expire on their own. A record that expires in the middle would look like a lost one.
                    expiry(client, false);
                    try {
                        (mode == Mode.IMPORT ? work.bring(ignored) : mode == Mode.CHECK ? work.prove(ignored)
                                : work.carryBack(Objects.requireNonNull(System.getenv("CW_RETURN_DB")))).forEach(System.out::println);
                    } finally { expiry(client, true); }
                    System.out.println("DONE " + mode);
                    return;
                }
                execute(client, source, run, mode);
            }
        } catch (Release.Stop e) {
            System.err.println("Migration stopped. " + e.getMessage() + ".");
            System.exit(1);
        } catch (RuntimeException | java.io.IOException | java.security.GeneralSecurityException e) {
            // Driver errors can contain document values, credentials or duplicate payment keys.
            System.err.println("Migration stopped (" + e.getClass().getSimpleName()
                    + "). Check snapshot, permissions, stage name and index compatibility.");
            System.exit(1);
        }
    }

    static void expiry(MongoClient client, boolean on) {
        client.getDatabase("admin").runCommand(new Document("setParameter", 1).append("ttlMonitorEnabled", on));
    }

    static String sealStage(String run) {
        if (!run.matches("[a-z][a-z0-9_]{0,23}")) throw new IllegalArgumentException("Invalid run name");
        return "cw_seal_stage_" + run;
    }

    static void execute(MongoClient client, String source, String run, Mode mode) {
        var db = client.getDatabase(source);
        if (mode == Mode.RECONCILE) {
            Reconcile.run(db).forEach(System.out::println);
            return;
        }
        var names = db.listCollectionNames().into(new TreeSet<>());
        var targets = new TreeMap<String, String>();
        for (String name : names) {
            if (!Ownership.OWNERS.containsKey(name)) {
                String label = Set.of("users", "team_members").contains(name) ? name : "unmapped";
                System.out.println("EXCLUDED " + label);
                continue;
            }
            System.out.printf("%s -> %s (estimated %d)%n", name, Ownership.OWNERS.get(name),
                    db.getCollection(name).estimatedDocumentCount());
            if (mode != Mode.PLAN) targets.put(name, Ownership.destination(name, run));
        }
        if (mode == Mode.PLAN) return;
        if (targets.isEmpty() || targets.containsValue(source)) throw new IllegalStateException();
        for (String bucket : List.of("uploads_fs", "energy_files")) {
            if (names.contains(bucket + ".files") != names.contains(bucket + ".chunks")) {
                throw new IllegalStateException("Incomplete GridFS pair");
            }
        }
        // Reject corrupt source buckets before creating any stage collections.
        for (String bucket : List.of("uploads_fs", "energy_files")) {
            if (names.contains(bucket + ".files")) GridIntegrity.check(db, bucket);
        }
        for (String target : new HashSet<>(targets.values())) {
            var existing = client.getDatabase(target).listCollectionNames().into(new HashSet<>());
            var expected = new HashSet<String>();
            targets.forEach((key, value) -> { if (value.equals(target)) expected.add(key); });
            if (mode == Mode.COPY ? !existing.isEmpty() : !existing.equals(expected)) {
                throw new IllegalStateException("Unexpected stage contents");
            }
        }
        for (var entry : targets.entrySet()) {
            String name = entry.getKey();
            var target = client.getDatabase(entry.getValue());
            var from = db.getCollection(name, RawBsonDocument.class);
            var to = target.getCollection(name, RawBsonDocument.class);
            if (mode == Mode.COPY) {
                target.createCollection(name);
                copy(from, to);
                indexes(from, target, name);
            }
            System.out.printf("VERIFIED %s %d%n", name, verify(from, to));
        }
    }

    private static void copy(MongoCollection<RawBsonDocument> from, MongoCollection<RawBsonDocument> to) {
        try (var rows = from.find().batchSize(128).iterator()) {
            var batch = new ArrayList<RawBsonDocument>();
            int bytes = 0;
            while (rows.hasNext()) {
                var row = rows.next();
                batch.add(row);
                bytes += row.getByteBuffer().remaining();
                if (batch.size() >= 128 || bytes >= 4 * 1024 * 1024) {
                    to.insertMany(batch);
                    batch.clear();
                    bytes = 0;
                }
            }
            if (!batch.isEmpty()) to.insertMany(batch);
        }
    }

    private static void indexes(MongoCollection<RawBsonDocument> from, MongoDatabase target, String name) {
        for (var spec : from.listIndexes()) {
            if ("_id_".equals(spec.getString("name"))) continue;
            spec.remove("v");
            spec.remove("ns");
            // A frozen rehearsal must not expire records during reconciliation.
            spec.remove("expireAfterSeconds");
            target.runCommand(new Document("createIndexes", name).append("indexes", List.of(spec)));
        }
        if (name.equals("certification_projects")) {
            var projects = target.getCollection(name);
            for (var key : List.of(new Document("client_id", 1).append("created_at",-1).append("_id",-1),
                    new Document("client_id", 1).append("id", 1).append("_id", 1),
                    new Document("reviewer_id", 1).append("id", 1).append("_id", 1))) {
                boolean found = projects.listIndexes().into(new ArrayList<>()).stream()
                        .anyMatch(i -> i.get("key", Document.class).toJson().equals(key.toJson())
                                && !i.containsKey("partialFilterExpression") && !Boolean.TRUE.equals(i.get("hidden"))
                                && !Boolean.TRUE.equals(i.get("sparse")));
                if (!found) projects.createIndex(key, new IndexOptions());
            }
        }
    }

    static long verify(MongoCollection<RawBsonDocument> from, MongoCollection<RawBsonDocument> to) {
        var sort = new Document("_id", 1);
        try (var left = from.find().sort(sort).batchSize(128).iterator();
             var right = to.find().sort(sort).batchSize(128).iterator()) {
            long count = 0;
            while (left.hasNext()) {
                if (!right.hasNext() || !left.next().getByteBuffer().asNIO().equals(right.next().getByteBuffer().asNIO())) {
                    throw new IllegalStateException("BSON mismatch");
                }
                count++;
            }
            if (right.hasNext()) throw new IllegalStateException("Extra records");
            return count;
        }
    }
}
