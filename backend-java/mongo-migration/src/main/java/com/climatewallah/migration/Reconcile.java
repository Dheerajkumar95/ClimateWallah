package com.climatewallah.migration;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBuckets;
import org.bson.Document;
import java.security.*;
import java.util.*;

/**
 * Read-only dry run over a frozen snapshot. It reports counts and digests only, never record values,
 * so the output can be kept with a migration record.
 */
final class Reconcile {
    /** child collection and field, then the collection whose id it names (alternatives after a slash). A plus sign marks a list of records. */
    private static final List<String> REFERENCES = List.of(
            "certification_projects client_id users", "certification_projects reviewer_id users",
            "certification_projects members+id users", "review_assignments project_id certification_projects",
            "payment_orders owner_id users", "payment_orders project_id certification_projects/energy_audits",
            "reviewer_earnings project_id certification_projects/energy_audits", "energy_reviews auditor_id users",
            "team_members uid users", "energy_audits client_id users", "payouts reviewer_id users", "reviewer_earnings reviewer_id users",
            "reviewer_applications user_id users", "reviewer_documents reviewer_id users", "team_members owner users",
            "notifications user_id users/admins", "energy_buildings client_id users", "energy_audits building_id energy_buildings",
            "energy_audits auditor_id users", "energy_bills audit_id energy_audits", "energy_documents audit_id energy_audits",
            "energy_visits audit_id energy_audits", "energy_requests audit_id energy_audits", "energy_messages audit_id energy_audits",
            "energy_assets audit_id energy_audits", "energy_actions audit_id energy_audits", "energy_credentials auditor_id users",
            "room_messages project certification_projects");
    /** Fields that hold a GridFS identifier or a complete storage key. */
    private static final List<String> FILES = List.of(
            "energy_bills file_id energy_files", "energy_documents file_id energy_files", "energy_credentials file_id energy_files",
            "energy_messages file_id energy_files", "reviewer_documents key uploads_fs", "room_messages key uploads_fs");

    record Finding(String check, String subject, long total, long problems) {
        public String toString() { return "%s %s total=%d problems=%d".formatted(check, subject, total, problems); }
    }

    private final MongoDatabase db;
    private final Set<String> names;
    private final List<Finding> findings = new ArrayList<>();
    private final Map<String, Map<String, Set<String>>> stored = new HashMap<>();

    private Reconcile(MongoDatabase db) {
        this.db = db;
        names = new TreeSet<>(db.listCollectionNames().into(new ArrayList<>()));
    }

    static List<Finding> run(MongoDatabase db) {
        var work = new Reconcile(db);
        work.collections();
        for (String bucket : List.of("uploads_fs", "energy_files")) work.digests(bucket);
        work.references();
        work.files();
        work.passwords();
        work.encrypted();
        Ledger.check(db, work.names, work.findings);
        return work.findings;
    }

    private void collections() {
        for (String name : names) {
            if (name.startsWith("system.")) continue;
            var rows = db.getCollection(name);
            long total = rows.countDocuments();
            String owner = Release.SKIPPED.contains(name) ? "not moved" : name.equals("team_members") ? "identity and public"
                    : name.startsWith("uploads_fs.") ? "by path" : Release.OWNERS.getOrDefault(name, "unresolved");
            findings.add(new Finding("OWNER", name + "->" + owner, total, owner.equals("unresolved") ? total : 0));
            if (name.endsWith(".files") || name.endsWith(".chunks")) continue;
            var group = rows.aggregate(List.of(Document.parse("{$match:{id:{$exists:true}}}"),
                    Document.parse("{$group:{_id:'$id',n:{$sum:1}}}"), Document.parse("{$match:{n:{$gt:1}}}"),
                    Document.parse("{$group:{_id:null,n:{$sum:{$subtract:['$n',1]}}}}"))).allowDiskUse(true).first();
            findings.add(new Finding("DUPLICATE_ID", name, total, group == null ? 0 : ((Number) group.get("n")).longValue()));
        }
    }

    private void digests(String bucket) {
        if (!names.contains(bucket + ".files")) return;
        var ids = new HashSet<String>();
        var keys = new HashSet<String>();
        long total = 0, broken = 0;
        var overall = sha();
        var files = GridFSBuckets.create(db, bucket);
        for (var file : db.getCollection(bucket + ".files").find().sort(new Document("_id", 1))) {
            total++;
            ids.add(String.valueOf(file.get("_id")));
            keys.add(String.valueOf(file.get("filename")));
            var one = sha();
            long size = 0;
            try (var in = files.openDownloadStream(new Document("v", file.get("_id")).toBsonDocument().get("v"))) {
                byte[] part = new byte[65536];
                for (int n; (n = in.read(part)) > 0; size += n) one.update(part, 0, n);
            } catch (com.mongodb.MongoException e) {
                size = -1;
            }
            if (size != ((Number) file.get("length")).longValue()) broken++;
            else overall.update(one.digest());
        }
        stored.put(bucket, Map.of("id", ids, "key", keys));
        findings.add(new Finding("FILE_DIGEST", bucket + " sha256=" + HexFormat.of().formatHex(overall.digest()), total, broken));
    }

    private void references() {
        for (String rule : REFERENCES) {
            var part = rule.split(" ");
            if (!names.contains(part[0])) continue;
            String list = part[1].contains("+") ? part[1].substring(0, part[1].indexOf('+')) : null;
            String field = part[1].replace('+', '.');
            var stages = new ArrayList<Document>();
            if (list != null) stages.add(new Document("$unwind", "$" + list));
            stages.add(new Document("$match", new Document(field, new Document("$nin", Arrays.asList(null, "")))));
            var all = new ArrayList<>(stages);
            all.add(new Document("$count", "n"));
            for (String target : part[2].split("/")) {
                stages.add(new Document("$lookup", new Document("from", target).append("localField", field).append("foreignField", "id")
                        .append("pipeline", List.of(new Document("$project", new Document("_id", 1)))).append("as", "target")));
                stages.add(new Document("$match", new Document("target", List.of())));
            }
            stages.add(new Document("$count", "n"));
            findings.add(new Finding("REFERENCE", part[0] + "." + field + "->" + part[2], count(part[0], all), count(part[0], stages)));
        }
    }

    private long count(String name, List<Document> pipeline) {
        var row = db.getCollection(name).aggregate(pipeline).allowDiskUse(true).first();
        return row == null ? 0 : ((Number) row.get("n")).longValue();
    }

    private void files() {
        var used = new HashMap<String, Set<String>>();
        for (String rule : FILES) {
            var part = rule.split(" ");
            if (!names.contains(part[0])) continue;
            String kind = part[1].equals("key") ? "key" : "id";
            var known = stored.getOrDefault(part[2], Map.of()).getOrDefault(kind, Set.of());
            long total = 0, missing = 0;
            for (var row : db.getCollection(part[0]).find(new Document(part[1], new Document("$nin", Arrays.asList(null, ""))))
                    .projection(new Document(part[1], 1))) {
                String value = String.valueOf(row.get(part[1]));
                total++;
                used.computeIfAbsent(part[2] + kind, k -> new HashSet<>()).add(value);
                if (!known.contains(value)) missing++;
            }
            findings.add(new Finding("FILE_REFERENCE", part[0] + "." + part[1], total, missing));
        }
        if (!names.contains("certification_projects")) return;
        var known = stored.getOrDefault("uploads_fs", Map.of()).getOrDefault("key", Set.of());
        long total = 0, missing = 0;
        for (var project : db.getCollection("certification_projects").find()
                .projection(new Document("id", 1).append("evidence", 1).append("media", 1))) {
            var records = new ArrayList<Object>(project.getList("media", Object.class, List.of()));
            if (project.get("evidence") instanceof Document groups)
                for (var group : groups.values()) if (group instanceof List<?> list) records.addAll(list);
            for (var record : records) if (record instanceof Document file) {
                total++;
                if (!known.contains("evidence/" + project.get("id") + "/" + file.get("filename"))) missing++;
            }
        }
        findings.add(new Finding("FILE_REFERENCE", "certification_projects.evidence", total, missing));
    }

    /** Java accepts bcrypt only. Another format would need a password reset. */
    private void passwords() {
        for (String name : List.of("users", "admins")) if (names.contains(name)) {
            var present = new Document("password_hash", new Document("$exists", true).append("$ne", null));
            findings.add(new Finding("PASSWORD_FORMAT", name, db.getCollection(name).countDocuments(present),
                    db.getCollection(name).countDocuments(new Document("$and", List.of(present,
                            new Document("password_hash", new Document("$not", java.util.regex.Pattern.compile("^[$]2[aby][$][0-9]{2}[$].{53}$"))))))));
        }
    }

    /** Values sealed by Python use another key and format, so each needs a controlled conversion. */
    private void encrypted() {
        for (String rule : List.of("users payout_profile.encrypted", "marketplace_settings credentials_encrypted",
                "marketplace_settings gateway.credentials_encrypted", "energy_ai_settings encrypted_key")) {
            var part = rule.split(" ");
            if (!names.contains(part[0])) continue;
            long n = db.getCollection(part[0]).countDocuments(new Document(part[1], new Document("$regex", "^gAAAA")));
            if (n > 0) findings.add(new Finding("ENCRYPTED_FIELD", part[0] + "." + part[1], n, n));
        }
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
