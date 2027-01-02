package com.climatewallah.migration;

import com.mongodb.client.*;
import com.mongodb.client.model.Filters;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.zip.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.json.*;

/**
 * Moves old audit records to a compressed file. The file is read back and compared with the database before anything is
 * removed, and nothing is removed unless the operator asks for it. mongoimport reads the file again.
 */
final class AuditArchive {
    /** A shorter time would remove records that belong to the open financial year. */
    static final int LEAST_DAYS=400;
    private static final JsonWriterSettings EXACT=JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

    private AuditArchive() {}

    static String run(MongoDatabase db,Path folder,int days,boolean remove,Instant now) throws IOException, GeneralSecurityException {
        if (days<LEAST_DAYS) throw new IllegalArgumentException("Keep at least "+LEAST_DAYS+" days");
        if (!Files.isDirectory(folder)) throw new IllegalArgumentException("The archive folder must exist");
        // Records store the time as ISO text in UTC, so a date alone is a safe border.
        String border=now.minus(Duration.ofDays(days)).atOffset(ZoneOffset.UTC).toLocalDate().toString();
        var rows=db.getCollection("audit_logs");
        Bson old=Filters.and(Filters.type("created_at",org.bson.BsonType.STRING),Filters.lt("created_at",border));
        long count=rows.countDocuments(old);
        if (count==0) return "NOTHING older than "+border;

        var file=folder.resolve("audit-before-"+border+"-"+now.truncatedTo(ChronoUnit.SECONDS).toString().replaceAll("[-:]","")+".ndjson.gz");
        var sum=MessageDigest.getInstance("SHA-256");
        Files.createFile(file,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try (var raw=FileChannelStream.open(file);
             var text=new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(new DigestOutputStream(raw,sum)),StandardCharsets.UTF_8));
             var found=rows.find(old).sort(new Document("_id",1)).batchSize(500).iterator()) {
            while (found.hasNext()) {
                text.write(found.next().toJson(EXACT));
                text.write('\n');
            }
        }
        String digest=HexFormat.of().formatHex(sum.digest());
        Files.writeString(file.resolveSibling(file.getFileName()+".sha256"),digest+"  "+file.getFileName()+"\n");

        var ids=verify(rows,file,digest);
        if (!remove) return "ARCHIVED "+ids.size()+" "+file.getFileName()+" (nothing removed)";
        long gone=0;
        for (int at=0;at<ids.size();at+=1000)
            gone+=rows.deleteMany(Filters.in("_id",ids.subList(at,Math.min(ids.size(),at+1000)))).getDeletedCount();
        rows.insertOne(new Document("id",UUID.randomUUID().toString()).append("actor_id","operator").append("actor_email",null)
                .append("actor_role","system").append("action","audit.archived").append("entity_type","audit_logs")
                .append("entity_id",file.getFileName().toString()).append("summary",gone+" audit records before "+border+" moved to an archive file")
                .append("metadata",new Document("records",gone).append("sha256",digest)).append("created_at",now.toString()));
        return "ARCHIVED "+ids.size()+" "+file.getFileName()+" and removed "+gone;
    }

    /** Reads the whole file again. Every line must equal the stored record. */
    static List<Object> verify(MongoCollection<Document> rows,Path file,String digest) throws IOException, GeneralSecurityException {
        var sum=MessageDigest.getInstance("SHA-256");
        var ids=new ArrayList<Object>();
        try (var raw=new DigestInputStream(Files.newInputStream(file),sum);
             var text=new BufferedReader(new InputStreamReader(new GZIPInputStream(raw),StandardCharsets.UTF_8))) {
            var part=new LinkedHashMap<Object,Document>();
            for (String line=text.readLine();;line=text.readLine()) {
                if (line!=null) {
                    var row=Document.parse(line);
                    part.put(row.get("_id"),row);
                }
                if (part.size()==500 || line==null) {
                    var stored=new HashMap<Object,Document>();
                    for (var row:rows.find(Filters.in("_id",part.keySet()))) stored.put(row.get("_id"),row);
                    if (!stored.equals(part)) throw new IllegalStateException("The archive differs from the database");
                    ids.addAll(part.keySet());
                    part.clear();
                }
                if (line==null) break;
            }
            raw.transferTo(OutputStream.nullOutputStream());
        }
        if (!HexFormat.of().formatHex(sum.digest()).equals(digest)) throw new IllegalStateException("The archive is damaged");
        return ids;
    }

    /** The file is on the disk, not only in the memory of the system, before records are removed. */
    private static final class FileChannelStream extends FilterOutputStream {
        private final java.nio.channels.FileChannel channel;
        private FileChannelStream(java.nio.channels.FileChannel channel) {
            super(new BufferedOutputStream(java.nio.channels.Channels.newOutputStream(channel)));
            this.channel=channel;
        }
        static FileChannelStream open(Path file) throws IOException { return new FileChannelStream(java.nio.channels.FileChannel.open(file,StandardOpenOption.WRITE)); }
        @Override public void write(byte[] data,int from,int length) throws IOException { out.write(data,from,length); }
        @Override public void close() throws IOException {
            if (!channel.isOpen()) return;
            flush();
            channel.force(true);
            super.close();
        }
    }
}
