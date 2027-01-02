package com.climatewallah.energy;

import com.climatewallah.platform.web.SessionClient;
import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.IndexOptions;
import jakarta.servlet.http.*;
import java.io.*;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class AuditorCredentials {
    private final SessionClient identity;
    private final GridFSBucket bucket;
    private final MongoCollection<Document> credentials;

    AuditorCredentials(MongoDatabase db,@Value("${cw.energy.identity-port:18081}") int port) {
        identity=new SessionClient(port,SessionClient.Target.CREDENTIALS);
        bucket=GridFSBuckets.create(db,"energy_files");
        credentials=db.getCollection("energy_credentials");
        credentials.createIndex(new Document("auditor_id",1).append("created_at",-1));
        credentials.createIndex(new Document("auditor_id",1).append("slot",1),
                new IndexOptions().unique(true).partialFilterExpression(exists("slot")));
    }

    @ModelAttribute
    void verify(HttpServletRequest req,HttpServletResponse resp) {
        var data=identity.authorize(req,resp);
        if (!data.path("id").isString() || data.path("id").asString().isBlank() || !data.path("role").isString()
                || !Set.of("admin","auditor").contains(data.path("role").asString())) throw new ResponseStatusException(FORBIDDEN);
        req.setAttribute("principal",Document.parse(data.toString()));
    }

    private List<Document> list(String id) {
        return credentials.find(eq("auditor_id",id))
                .projection(new Document("_id",0).append("file_id",0).append("slot",0))
                .sort(new Document("created_at",-1)).limit(30).into(new ArrayList<>());
    }

    @GetMapping("/auditor/credentials")
    Document mine(@RequestAttribute("principal") Document user) {
        if (!"auditor".equals(user.get("role"))) throw new ResponseStatusException(FORBIDDEN);
        return new Document("status",user.get("auditor_status")).append("credential",user.get("credential"))
                .append("documents",list(user.getString("id")));
    }

    @GetMapping("/auditors/{id}/credentials")
    List<Document> directory(@PathVariable String id,@RequestAttribute("principal") Document user) {
        if (!"admin".equals(user.get("role"))) throw new ResponseStatusException(FORBIDDEN);
        return list(id);
    }

    @PostMapping("/auditor/credentials")
    Document upload(@RequestAttribute("principal") Document user,@RequestParam String kind,@RequestParam MultipartFile file) throws IOException {
        if (!"auditor".equals(user.get("role")) || !Boolean.TRUE.equals(user.get("email_verified")))
            throw new ResponseStatusException(FORBIDDEN);
        if (!Set.of("pending","changes_requested").contains(Objects.toString(user.get("auditor_status"),"")))
            throw new ResponseStatusException(CONFLICT);
        if (!Set.of("qualification","accreditation","experience").contains(kind)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        if (file.getSize()>5000000) throw new ResponseStatusException(HttpStatus.valueOf(413));
        byte[] bytes=file.getBytes();
        if (!"application/pdf".equals(EnergyDocuments.type(bytes))) throw new ResponseStatusException(BAD_REQUEST);
        String owner=user.getString("id");
        int slot=(int)credentials.countDocuments(eq("auditor_id",owner));
        if (slot>=20) throw new ResponseStatusException(CONFLICT);
        String id=UUID.randomUUID().toString();
        var meta=new Document("auditor_id",owner).append("kind","credential");
        if (Boolean.TRUE.equals(user.get("is_demo"))) meta.append("is_demo",true).append("demo_batch_id",user.get("demo_batch_id"));
        var fid=bucket.uploadFromStream(id,new ByteArrayInputStream(bytes),new GridFSUploadOptions().metadata(meta));
        var row=new Document(meta).append("kind",kind).append("id",id).append("file_id",fid.toHexString())
                .append("created_at",Instant.now().toString()).append("slot",slot);
        try { credentials.insertOne(row); }
        catch (MongoWriteException error) {
            bucket.delete(fid);
            if (error.getCode()==11000) throw new ResponseStatusException(CONFLICT);
            throw error;
        }
        return new Document("id",id).append("kind",kind);
    }

    @GetMapping("/auditors/{id}/credentials/{docid}")
    ResponseEntity<byte[]> download(@PathVariable String id,@PathVariable String docid,@RequestAttribute("principal") Document user) {
        if (!"admin".equals(user.get("role")) && !id.equals(user.get("id"))) throw new ResponseStatusException(FORBIDDEN);
        var row=credentials.find(and(eq("id",docid),eq("auditor_id",id))).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        var fid=new ObjectId(row.getString("file_id"));
        var file=bucket.find(eq("_id",fid)).first();
        if (file==null || file.getMetadata()==null || !id.equals(file.getMetadata().get("auditor_id"))
                || !"credential".equals(file.getMetadata().get("kind")) || file.getLength()>5000000)
            throw new ResponseStatusException(NOT_FOUND);
        var out=new ByteArrayOutputStream();
        bucket.downloadToStream(fid,out);
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\"credential.pdf\"")
                .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF).body(out.toByteArray());
    }
}
