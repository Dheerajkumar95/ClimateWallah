package com.climatewallah.migration;

import com.mongodb.client.*;
import com.mongodb.client.model.IndexOptions;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.function.*;
import org.bson.Document;
import org.bson.RawBsonDocument;
import org.bson.types.ObjectId;

/**
 * Brings a frozen snapshot of the FastAPI database into the databases that the Java services open, proves that nothing got lost,
 * and brings the records back for a return to FastAPI. Source databases are only read. A target must be empty.
 *
 * Most records are copied byte for byte. The exceptions are listed in {@link #into}: FastAPI keeps every upload in one bucket
 * and names it by a path, while each Java service owns a bucket and names a file by its record.
 */
final class Release {
    /** Sessions and counters of refused logins. Everybody signs in once after the change. */
    static final Set<String> SKIPPED = Set.of("auth_sessions", "login_attempts");
    private static final List<String> DATABASES = List.of("identity", "public", "cert", "energy", "docs", "pay", "views");
    private static final String FILES = "uploads_fs", OLD_NAME = "legacy_key";
    /** The service that opens each collection. Verification and role changes exist in Java only. FastAPI ignores them after a return,
     *  and a second move finds them again. This differs from the planned split of {@link Ownership}. */
    static final Map<String, String> OWNERS = owners();
    /** Collection and bucket that hold a file which FastAPI names by a path. */
    private static final Map<String, List<String>> KEYED = Map.of("room_messages", List.of("cert", "room_files"),
            "reviewer_documents", List.of("pay", "professional_files"), "professional_kyc_documents", List.of("pay", "professional_files"),
            "reviewer_welcome_attachments", List.of("pay", "professional_files"));
    private static final Map<String, List<String>> BUCKETS = Map.of("cert", List.of("certification_files", "issued_documents", "room_files",
            "authority_awards", "checklist_guides"), "pay", List.of("professional_files"), "docs", List.of(FILES));

    private static Map<String, String> owners() {
        var map = new TreeMap<String, String>();
        Ownership.OWNERS.forEach((name, owner) -> map.put(name, owner.substring(3)));
        for (String rule : List.of("identity users energy_auditor_applications energy_signup_limits",
                "pay professional_kyc professional_kyc_documents professional_role_changes kyc_fields reviewer_applications reviewer_documents reviewer_welcome_attachments reviewer_earnings payouts audit_logs",
                "cert room_messages", "energy energy_messages energy_ai_settings energy_files.files energy_files.chunks")) {
            var part = rule.split(" ");
            for (int i = 1; i < part.length; i++) map.put(part[i], part[0]);
        }
        SKIPPED.forEach(map::remove);
        map.remove(FILES + ".files");
        map.remove(FILES + ".chunks");
        return Map.copyOf(map);
    }

    static String database(String owner, String run) {
        if (!run.matches("[a-z][a-z0-9_]{0,23}")) throw new IllegalArgumentException("Invalid run name");
        return "cw_" + owner + "_release_" + run;
    }

    /** A reason that the operator can act on. It names collections and counts, never a value. */
    static final class Stop extends IllegalStateException {
        Stop(String reason) { super(reason); }
    }

    private record Place(String owner, String bucket, String name, Document added) {}

    private final MongoClient client;
    private final MongoDatabase old;
    private final String run;
    private final Supplier<Sealed> keys;
    private final List<String> report = new ArrayList<>();
    /** Records that name each file. FastAPI looks at the file name only, so several records can share one file. */
    private final Map<String, Set<String>> evidence = new HashMap<>();
    private final Map<String, Object> finalized = new HashMap<>(), stored = new HashMap<>();
    private final Map<String, String> newest = new HashMap<>();
    private Set<String> names = Set.of();

    Release(MongoClient client, String old, String run, Supplier<Sealed> keys) {
        this.client = client;
        this.old = client.getDatabase(old);
        this.run = run;
        this.keys = keys;
        DATABASES.forEach(owner -> database(owner, run));
    }

    private MongoDatabase db(String owner) { return client.getDatabase(database(owner, run)); }
    private void line(String text, Object... values) { report.add(text.formatted(values)); }

    // From FastAPI to Java

    List<String> bring(Set<String> ignored) {
        survey(ignored);
        for (String bucket : List.of(FILES, "energy_files")) if (names.contains(bucket + ".files")) GridIntegrity.check(old, bucket);
        for (String owner : DATABASES)
            if (db(owner).listCollectionNames().first() != null) throw new Stop("Target " + database(owner, run) + " is not empty. Choose a new run name");
        for (String name : names) {
            if (SKIPPED.contains(name) || ignored.contains(name) || name.startsWith(FILES + ".")) continue;
            if (name.equals("team_members")) {
                line("COPIED %s %d", name, move(old, name, db("identity"), name, Release::invitation, this::into)
                        + move(old, name, db("public"), "public_staff", row -> !invitation(row), this::into));
                continue;
            }
            line("COPIED %s %d", name, move(old, name, db(OWNERS.get(name)), name, row -> true, this::into));
        }
        files();
        prove(ignored);
        return report;
    }

    /** Reads every source record again and compares it with the stored one turned back into the old form. */
    List<String> prove(Set<String> ignored) {
        if (names.isEmpty()) survey(ignored);
        for (String name : names) {
            if (SKIPPED.contains(name)) { line("SKIPPED %s %d", name, old.getCollection(name).countDocuments()); continue; }
            if (ignored.contains(name)) { line("IGNORED %s %d", name, old.getCollection(name).countDocuments()); continue; }
            if (name.startsWith(FILES + ".")) continue;
            long total;
            if (name.equals("team_members"))
                total = same(name, db("identity").getCollection(name), Release::invitation) + same(name, db("public").getCollection("public_staff"), row -> !invitation(row));
            else total = same(name, db(OWNERS.get(name)).getCollection(name), row -> true);
            line("VERIFIED %s %d", name, total);
        }
        if (names.contains(FILES + ".files")) line("VERIFIED %s %d", FILES, sameFiles());
        reachable();
        return report;
    }

    private void survey(Set<String> ignored) {
        names = new TreeSet<>(old.listCollectionNames().into(new ArrayList<>()));
        names.removeIf(name -> name.startsWith("system."));
        if (names.isEmpty()) throw new Stop("The snapshot has no collections. Check its name");
        var unknown = new TreeSet<>(names);
        unknown.removeAll(OWNERS.keySet());
        unknown.removeAll(SKIPPED);
        unknown.removeAll(ignored);
        unknown.removeAll(Set.of("team_members", FILES + ".files", FILES + ".chunks"));
        if (!unknown.isEmpty()) throw new Stop("Collections without an owner: " + unknown + ". Decide about each, then name those to leave out in CW_IGNORE_COLLECTIONS");
        for (String bucket : List.of(FILES, "energy_files")) if (names.contains(bucket + ".files") != names.contains(bucket + ".chunks"))
            throw new Stop("Incomplete file bucket " + bucket);
        for (var file : old.getCollection(FILES + ".files").find().projection(new Document("filename", 1)).sort(new Document("_id", 1)))
            stored.putIfAbsent(String.valueOf(file.get("filename")), file.get("_id"));
        for (var row : old.getCollection("reviewer_documents").find().sort(new Document("uploaded_at", 1).append("_id", 1)))
            newest.put(slot(row), String.valueOf(row.get("id")));
        for (var project : old.getCollection("certification_projects").find().projection(new Document("id", 1).append("evidence", 1).append("media", 1).append("official_record.finalized_at", 1))) {
            finalized.put(String.valueOf(project.get("id")), child(project, "official_record").get("finalized_at"));
            for (var record : attachments(project)) evidence.computeIfAbsent("evidence/" + project.get("id") + "/" + record.get("filename"), key -> new TreeSet<>()).add(String.valueOf(record.get("id")));
        }
    }

    private static boolean invitation(Document row) { return row.containsKey("owner"); }
    private static String slot(Document row) { return row.get("reviewer_id") + "|" + row.get("document_type"); }
    private static Document child(Document row, String name) { return row.get(name) instanceof Document found ? found : new Document(); }
    private static List<Document> attachments(Document project) {
        var out = new ArrayList<Document>();
        if (project.get("media") instanceof List<?> list) list.forEach(item -> { if (item instanceof Document file) out.add(file); });
        for (var group : child(project, "evidence").values())
            if (group instanceof List<?> list) list.forEach(item -> { if (item instanceof Document file) out.add(file); });
        // An edited file keeps its former versions, so that the original can come back.
        for (var file : List.copyOf(out)) if (child(file, "edited").get("changes") instanceof List<?> changes)
            changes.forEach(item -> { if (item instanceof Document change && change.get("file") instanceof Document former) out.add(former); });
        return out;
    }

    /** The complete list of changes to a record. Returns null for a record that is copied unchanged. */
    private Document into(String name, Document row) {
        switch (name) {
            case "users" -> {
                if (!(child(row, "payout_profile").get("encrypted") instanceof String token)) return null;
                var bank = new Document(child(row, "payout_profile"));
                try { bank.put("encrypted", keys.get().convert("profile:" + row.get("id"), token)); }
                catch (GeneralSecurityException unreadable) { throw new Stop("A payout profile cannot be opened. Check CW_LEGACY_DATA_KEY, then run SEALS for the count"); }
                return new Document(row).append("payout_profile", bank);
            }
            case "marketplace_settings" -> {
                // The move never switches payments on. An administrator enters the gateway keys again when the owner decides so.
                var next = new Document(row);
                if (next.containsKey("paid_mode")) next.put("paid_mode", false);
                next.remove("credentials_encrypted");
                if (row.get("gateway") instanceof Document gateway) {
                    gateway = new Document(gateway);
                    gateway.remove("credentials_encrypted");
                    next.put("gateway", gateway);
                }
                return next.equals(row) ? null : next;
            }
            case "reviewer_documents" -> {
                // Java keeps the current document of each type under this identifier, so that a new upload replaces it.
                var next = keyed(name, row);
                String id = String.valueOf(row.get("id"));
                next.put("_id", slot(row) + (id.equals(newest.get(slot(row))) ? "" : "|" + id));
                return next;
            }
            case "room_messages", "reviewer_welcome_attachments" -> { return row.get("key") instanceof String ? keyed(name, row) : null; }
            default -> { return null; }
        }
    }

    private Document keyed(String name, Document row) {
        var next = new Document(row);
        Object file = stored.get(String.valueOf(row.get("key")));
        if (file != null) next.put("key", file);
        return next;
    }

    /** Turns a stored record back. The gateway keys and the payment switch cannot be turned back, so the caller compares them by rule. */
    private Document back(String name, Document row) {
        var next = new Document(row);
        switch (name) {
            case "users" -> {
                if (!(child(row, "payout_profile").get("encrypted") instanceof String value)) return next;
                try { next.put("payout_profile", new Document(child(row, "payout_profile")).append("encrypted", keys.get().back("profile:" + row.get("id"), value))); }
                catch (GeneralSecurityException unreadable) { throw new Stop("A payout profile of the release cannot be opened. Check CW_PAY_PREVIEW_KEY"); }
            }
            case "room_messages", "reviewer_documents", "reviewer_welcome_attachments" -> {
                if (!(row.get("key") instanceof ObjectId id)) return next;
                var file = db(KEYED.get(name).getFirst()).getCollection(KEYED.get(name).getLast() + ".files").find(new Document("_id", id)).first();
                if (file != null) next.put("key", key(KEYED.get(name).getLast(), file, row));
            }
            default -> { }
        }
        return next;
    }

    /** The path under which FastAPI looks for a file. A file that arrived with the move still knows it. */
    private static String key(String bucket, Document file, Document row) {
        var meta = child(file, "metadata");
        if (meta.get(OLD_NAME) instanceof String known) return known;
        String name = String.valueOf(file.get("filename"));
        return switch (bucket) {
            case "certification_files" -> "evidence/" + meta.get("project_id") + "/" + name;
            case "issued_documents" -> "certificates/" + name;
            case "room_files" -> "room/" + meta.get("project") + "/" + name + ending(row.get("filename"));
            case "authority_awards" -> "awards/" + meta.get("project") + "/" + name + ".pdf";
            case "checklist_guides" -> "checklist-guides/" + name + ".pdf";
            case "professional_files" -> "welcome".equals(meta.get("type")) ? "reviewer-welcome/" + name + ".pdf"
                    : "reviewer-documents/" + meta.get("owner") + "/" + name + ending(row.get("original_name"));
            default -> name;
        };
    }
    private static String ending(Object name) {
        String text = String.valueOf(name);
        return text.contains(".") ? text.substring(text.lastIndexOf('.')).toLowerCase(Locale.ROOT) : "";
    }

    /** Where a file goes, by the path that FastAPI gave it. An unknown path stays with the website files under its old name. */
    private Place place(Document file) {
        String key = String.valueOf(file.get("filename"));
        var part = key.split("/", -1);
        var meta = child(file, "metadata");
        String last = part[part.length - 1], stem = last.contains(".") ? last.substring(0, last.lastIndexOf('.')) : last;
        return switch (part[0] + "/" + part.length) {
            case "evidence/3" -> {
                var ids = List.copyOf(evidence.getOrDefault(key, Set.of(stem)));
                // A search for one identifier also finds it in a list.
                yield new Place("cert", "certification_files", last, new Document("project_id", part[1]).append("id", ids.size() == 1 ? ids.getFirst() : ids));
            }
            case "certificates/2" -> {
                String project = last.replaceFirst("-(certificate|docket|review-report)[.]pdf$", "");
                yield new Place("cert", "issued_documents", last, new Document("project_id", project).append("finalized_at", finalized.get(project)));
            }
            case "room/3" -> new Place("cert", "room_files", stem, new Document("project", part[1]));
            case "awards/3" -> new Place("cert", "authority_awards", stem, new Document("project", part[1]));
            case "checklist-guides/2" -> new Place("cert", "checklist_guides", stem, new Document());
            case "reviewer-documents/3" -> new Place("pay", "professional_files", stem, new Document("owner", part[1]).append("type", Objects.requireNonNullElse(meta.get("document_type"), Objects.requireNonNullElse(meta.get("type"), "document"))));
            case "reviewer-welcome/2" -> new Place("pay", "professional_files", stem, new Document("owner", meta.get("uploaded_by")).append("type", "welcome"));
            default -> new Place("docs", FILES, null, new Document());
        };
    }

    private void files() {
        if (!names.contains(FILES + ".files")) return;
        var moved = new TreeMap<String, Integer>();
        for (var file : old.getCollection(FILES + ".files").find()) {
            var to = place(file);
            var next = new Document(file);
            if (to.name() != null) {
                next.put("filename", to.name());
                var meta = new Document(child(file, "metadata"));
                meta.putAll(to.added());
                next.put("metadata", meta.append(OLD_NAME, file.get("filename")));
            }
            var target = db(to.owner());
            copy(old.getCollection(FILES + ".chunks", RawBsonDocument.class).find(new Document("files_id", file.get("_id"))).sort(new Document("n", 1)),
                    target.getCollection(to.bucket() + ".chunks", RawBsonDocument.class));
            target.getCollection(to.bucket() + ".files").insertOne(next);
            moved.merge(to.owner() + "." + to.bucket(), 1, Integer::sum);
        }
        // The driver creates these only for an empty bucket.
        BUCKETS.forEach((owner, list) -> list.forEach(bucket -> bucketIndexes(db(owner), bucket)));
        moved.forEach((to, n) -> line("FILES %s %d", to, n));
    }
    private static void bucketIndexes(MongoDatabase db, String bucket) {
        db.getCollection(bucket + ".files").createIndex(new Document("filename", 1).append("uploadDate", 1));
        db.getCollection(bucket + ".chunks").createIndex(new Document("files_id", 1).append("n", 1), new IndexOptions().unique(true));
    }

    private static void copy(FindIterable<RawBsonDocument> rows, MongoCollection<RawBsonDocument> to) {
        var batch = new ArrayList<RawBsonDocument>();
        int bytes = 0;
        try (var all = rows.batchSize(128).iterator()) {
            while (all.hasNext()) {
                var row = all.next();
                batch.add(row);
                bytes += row.getByteBuffer().remaining();
                if (batch.size() >= 128 || bytes >= 4 * 1024 * 1024) { to.insertMany(batch); batch.clear(); bytes = 0; }
            }
        }
        if (!batch.isEmpty()) to.insertMany(batch);
    }

    private static final org.bson.codecs.DocumentCodec CODEC = new org.bson.codecs.DocumentCodec();

    /** Copies the records, changed by the rule or byte for byte, and the indexes. */
    private static long move(MongoDatabase source, String name, MongoDatabase target, String as, Predicate<Document> mine, BiFunction<String, Document, Document> rule) {
        var to = target.getCollection(as, RawBsonDocument.class);
        target.createCollection(as);
        long count = 0;
        var batch = new ArrayList<RawBsonDocument>();
        int bytes = 0;
        boolean plain = name.endsWith(".chunks") || name.endsWith(".files");
        try (var rows = source.getCollection(name, RawBsonDocument.class).find().batchSize(128).iterator()) {
            while (rows.hasNext()) {
                var raw = rows.next();
                if (!plain) {
                    var row = raw.decode(CODEC);
                    if (!mine.test(row)) continue;
                    var next = rule.apply(name, row);
                    if (next != null) raw = new RawBsonDocument(next, CODEC);
                }
                batch.add(raw);
                count++;
                bytes += raw.getByteBuffer().remaining();
                if (batch.size() >= 128 || bytes >= 4 * 1024 * 1024) { to.insertMany(batch); batch.clear(); bytes = 0; }
            }
        }
        if (!batch.isEmpty()) to.insertMany(batch);
        for (var spec : source.getCollection(name).listIndexes()) {
            if ("_id_".equals(spec.getString("name"))) continue;
            spec.remove("v");
            spec.remove("ns");
            target.runCommand(new Document("createIndexes", as).append("indexes", List.of(spec)));
        }
        return count;
    }

    private long same(String name, MongoCollection<Document> target, Predicate<Document> mine) {
        boolean renumbered = name.equals("reviewer_documents");
        long count = 0;
        var raw = target.withDocumentClass(RawBsonDocument.class);
        try (var rows = old.getCollection(name, RawBsonDocument.class).find().batchSize(128).iterator()) {
            while (rows.hasNext()) {
                var left = rows.next();
                var row = name.endsWith(".chunks") ? null : left.decode(CODEC);
                if (row != null && !mine.test(row)) continue;
                var right = raw.find(new Document(renumbered ? "id" : "_id", renumbered ? row.get("id") : left.get("_id"))).first();
                if (right == null) throw new Stop("A record of " + name + " is missing in the release");
                count++;
                if (right.getByteBuffer().asNIO().equals(left.getByteBuffer().asNIO())) continue;
                if (row == null || !equal(name, row, right.decode(CODEC))) throw new Stop("A record of " + name + " differs in the release");
            }
        }
        if (target.countDocuments() != count) throw new Stop("The release has additional records in " + name + ". Check it before the services start for the first time");
        return count;
    }

    private boolean equal(String name, Document before, Document after) {
        if (name.equals("marketplace_settings")) return after.equals(into(name, before));
        var back = back(name, after);
        if (name.equals("reviewer_documents")) {
            back.put("_id", before.get("_id"));
        } else if (name.equals("users") && child(before, "payout_profile").get("encrypted") instanceof String token) {
            // Sealing adds random bytes, so the readable values are compared.
            try {
                if (!Arrays.equals(keys.get().open(token), keys.get().open(child(back, "payout_profile").getString("encrypted")))) return false;
            } catch (GeneralSecurityException unreadable) { return false; }
            back.put("payout_profile", new Document(child(back, "payout_profile")).append("encrypted", token));
        }
        return back.equals(before);
    }

    private long sameFiles() {
        long count = 0;
        for (var file : old.getCollection(FILES + ".files").find()) {
            var to = place(file);
            var target = db(to.owner());
            var id = new Document("_id", file.get("_id"));
            var next = target.getCollection(to.bucket() + ".files").find(id).first();
            if (next == null) throw new Stop("A file is missing in " + to.bucket());
            if (to.name() != null) {
                var meta = new Document(child(next, "metadata"));
                next.put("filename", meta.remove(OLD_NAME));
                // The added values are removed, unless the file had the same value before.
                for (String added : to.added().keySet()) if (!child(file, "metadata").containsKey(added)) meta.remove(added);
                if (!file.containsKey("metadata")) next.remove("metadata"); else next.put("metadata", meta);
            }
            if (!next.equals(file)) throw new Stop("The description of a file differs in " + to.bucket());
            var query = new Document("files_id", file.get("_id"));
            var order = new Document("n", 1);
            try (var left = old.getCollection(FILES + ".chunks", RawBsonDocument.class).find(query).sort(order).batchSize(16).iterator();
                 var right = target.getCollection(to.bucket() + ".chunks", RawBsonDocument.class).find(query).sort(order).batchSize(16).iterator()) {
                while (left.hasNext())
                    if (!right.hasNext() || !left.next().getByteBuffer().asNIO().equals(right.next().getByteBuffer().asNIO())) throw new Stop("The content of a file differs in " + to.bucket());
                if (right.hasNext()) throw new Stop("A file has additional content in " + to.bucket());
            }
            count++;
        }
        return count;
    }

    /** Asks for each attachment the way the Java services do. A file that FastAPI could not find either is reported, not hidden. */
    private void reachable() {
        long total = 0, lost = 0, absent = 0;
        var cert = db("cert");
        for (var project : cert.getCollection("certification_projects").find().projection(new Document("id", 1).append("evidence", 1).append("media", 1).append("authority_award.id", 1))) {
            for (var record : attachments(project)) {
                total++;
                if (cert.getCollection("certification_files.files").find(new Document("metadata.project_id", project.get("id")).append("metadata.id", record.get("id"))
                        .append("filename", record.get("filename"))).first() != null) continue;
                if (stored.containsKey("evidence/" + project.get("id") + "/" + record.get("filename"))) lost++; else absent++;
            }
            Object award = child(project, "authority_award").get("id");
            if (award != null) {
                total++;
                if (cert.getCollection("authority_awards.files").find(new Document("filename", award).append("metadata.project", project.get("id"))).first() == null) {
                    if (stored.containsKey("awards/" + project.get("id") + "/" + award + ".pdf")) lost++; else absent++;
                }
            }
        }
        for (var entry : KEYED.entrySet()) for (var row : db(entry.getValue().getFirst()).getCollection(entry.getKey()).find(new Document("key", new Document("$ne", null)))) {
            total++;
            if (!(row.get("key") instanceof ObjectId id)) { absent++; continue; }
            var file = db(entry.getValue().getFirst()).getCollection(entry.getValue().getLast() + ".files").find(new Document("_id", id).append("filename", row.get("id"))).first();
            var meta = file == null ? new Document() : child(file, "metadata");
            boolean mine = switch (entry.getKey()) {
                case "room_messages" -> Objects.equals(meta.get("project"), row.get("project"));
                case "reviewer_documents", "professional_kyc_documents" -> Objects.equals(meta.get("owner"), row.get("reviewer_id"));
                default -> true;
            };
            if (file == null || !mine) lost++;
        }
        line("ATTACHMENTS %d, without a file already in FastAPI %d", total, absent);
        if (lost > 0) throw new Stop(lost + " attachments have a file that the Java services would not find");
    }

    // From Java back to FastAPI

    /** Writes all records, including those made after the change, into a new database for FastAPI. */
    List<String> carryBack(String target) {
        if (!target.matches("[a-zA-Z][a-zA-Z0-9_-]{0,37}") || Set.of("admin", "local", "config").contains(target) || target.startsWith("cw_") || target.equals(old.getName()))
            throw new Stop("CW_RETURN_DB must name a new database");
        var into = client.getDatabase(target);
        if (into.listCollectionNames().first() != null) throw new Stop("Database " + target + " is not empty");
        var known = new HashMap<String, Set<String>>();
        OWNERS.forEach((name, owner) -> known.computeIfAbsent(owner, key -> new HashSet<>()).add(name));
        for (String owner : DATABASES) for (String name : new TreeSet<>(db(owner).listCollectionNames().into(new ArrayList<>()))) {
            String bucket = name.replaceFirst("[.](files|chunks)$", "");
            if (!bucket.equals(name) && BUCKETS.getOrDefault(owner, List.of()).contains(bucket)) continue;
            if (owner.equals("public") && name.equals("public_staff") || owner.equals("identity") && name.equals("team_members")) {
                line("RETURNED %s %d", name, append(db(owner), name, into, "team_members"));
            } else if (known.getOrDefault(owner, Set.of()).contains(name)) {
                line("RETURNED %s %d", name, append(db(owner), name, into, name));
            } else line("JAVA ONLY %s %d", owner + "." + name, db(owner).getCollection(name).countDocuments());
        }
        long count = 0;
        for (var entry : BUCKETS.entrySet()) for (String bucket : entry.getValue()) count += filesBack(db(entry.getKey()), bucket, into);
        if (count > 0) bucketIndexes(into, FILES);
        line("RETURNED %s %d", FILES, count);
        long made = 0;
        for (var project : db("cert").getCollection("certification_projects").find(new Document("official_record.finalized_at", new Document("$ne", null))).projection(new Document("id", 1)))
            if (into.getCollection(FILES + ".files").find(new Document("filename", "certificates/" + project.get("id") + "-review-report.pdf")).first() == null) made++;
        // Java writes these documents on request. FastAPI writes them once, with the decision.
        line("DECISIONS without a stored document %d", made);
        return report;
    }

    private long append(MongoDatabase source, String name, MongoDatabase target, String as) {
        long count = 0;
        boolean plain = name.endsWith(".chunks") || name.endsWith(".files");
        var to = target.getCollection(as, RawBsonDocument.class);
        try (var rows = source.getCollection(name, RawBsonDocument.class).find().batchSize(64).iterator()) {
            while (rows.hasNext()) {
                var raw = rows.next();
                if (!plain) {
                    var row = raw.decode(CODEC);
                    var next = back(name, row);
                    if (name.equals("marketplace_settings")) payments(next);
                    if (!next.equals(row)) raw = new RawBsonDocument(next, CODEC);
                }
                to.insertOne(raw);
                count++;
            }
        }
        return count;
    }

    /** The payment switch and the gateway keys of FastAPI come from the snapshot, because the release never had them. */
    private void payments(Document row) {
        var before = old.getCollection("marketplace_settings").find(new Document("_id", row.get("_id"))).first();
        if (before == null) return;
        for (String name : List.of("paid_mode", "credentials_encrypted", "gateway")) if (before.containsKey(name)) row.put(name, before.get(name)); else row.remove(name);
    }

    private long filesBack(MongoDatabase source, String bucket, MongoDatabase into) {
        long count = 0;
        // The names that people gave to their files are in the records.
        var titles = new HashMap<String, Document>();
        for (var entry : KEYED.entrySet()) if (entry.getValue().getLast().equals(bucket))
            for (var row : source.getCollection(entry.getKey()).find()) titles.put(String.valueOf(row.get("id")), row);
        if (bucket.equals("certification_files")) for (var project : source.getCollection("certification_projects").find().projection(new Document("evidence", 1).append("media", 1)))
            for (var file : attachments(project)) titles.put(String.valueOf(file.get("filename")), file);
        for (var file : source.getCollection(bucket + ".files").find()) {
            var row = titles.getOrDefault(String.valueOf(file.get("filename")), new Document());
            var next = new Document(file);
            if (!bucket.equals(FILES)) {
                String key = key(bucket, file, row);
                var meta = new Document(child(file, "metadata"));
                meta.remove(OLD_NAME);
                if (meta.get("originalName") == null) meta.put("originalName", Objects.requireNonNullElse(row.get("original_name"),
                        Objects.requireNonNullElse(row.get("filename"), key.substring(key.lastIndexOf('/') + 1))));
                next.append("filename", key).append("metadata", meta);
            }
            into.getCollection(FILES + ".files").insertOne(next);
            copy(source.getCollection(bucket + ".chunks", RawBsonDocument.class).find(new Document("files_id", file.get("_id"))).sort(new Document("n", 1)),
                    into.getCollection(FILES + ".chunks", RawBsonDocument.class));
            count++;
        }
        return count;
    }
}
