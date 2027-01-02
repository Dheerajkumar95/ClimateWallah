package com.climatewallah.energy;

import com.climatewallah.energy.EnergyWorkspace.Actor;
import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import com.mongodb.client.model.IndexOptions;
import jakarta.servlet.http.*;
import java.io.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("energy-preview")
@RequestMapping("/api/energy")
final class EnergyBills {
    private static final String SECTION="11_Energy_Bills";
    private final MongoDatabase db;
    private final MongoCollection<Document> bills;
    private final EnergyActivity activity;
    private final EnergyWorkspace workspace;
    private final AuditGrants grants;
    private final BillData extraction;
    private final GridFSBucket files;

    EnergyBills(MongoDatabase db,EnergyActivity activity,EnergyWorkspace workspace,AuditGrants grants,BillData extraction) {
        this.db=db;
        this.activity=activity;
        this.workspace=workspace;
        this.grants=grants;
        this.extraction=extraction;
        files=GridFSBuckets.create(db,"energy_files");
        bills=db.getCollection("energy_bills");
        for (String key : List.of("month","sha256","id"))
            com.climatewallah.platform.web.Indexes.unique(bills,new Document("audit_id",1).append(key,1),exists(key));
    }

    @ModelAttribute
    void authorize(HttpServletRequest req,HttpServletResponse resp) { workspace.authorize(req,resp); }

    private Document bill(String id,String bid) {
        var row=bills.find(and(eq("audit_id",id),eq("id",bid))).first();
        if (row==null) throw new ResponseStatusException(NOT_FOUND);
        return row;
    }

    private static Bson current(Document old) {
        return and(eq("_id",old.get("_id")),eq("audit_id",old.get("audit_id")),eq("file_id",old.get("file_id")),
                eq("sha256",old.get("sha256")),old.containsKey("revision")?eq("revision",old.get("revision")):exists("revision",false));
    }

    private static final String DUPLICATE="Bill or month already exists";
    @PostMapping("/audits/{id}/bills")
    Document upload(@PathVariable String id,@RequestAttribute("actor") Actor actor,@RequestParam String month,
                    @RequestParam(defaultValue="false") boolean consent,@RequestParam MultipartFile file) throws Exception {
        return store(id,actor,month,consent,file,null);
    }

    @PutMapping("/audits/{id}/bills/{bid}/file")
    Document replace(@PathVariable String id,@PathVariable String bid,@RequestAttribute("actor") Actor actor,
                     @RequestParam(defaultValue="false") boolean consent,@RequestParam MultipartFile file) throws Exception {
        grants.scoped(id,actor,SECTION,true);
        var old=bill(id,bid);
        return store(id,actor,old.getString("month"),consent,file,old);
    }

    private Document store(String id,Actor actor,String month,boolean consent,MultipartFile file,Document old) throws Exception {
        var audit=grants.scoped(id,actor,SECTION,true);
        if (consent && (actor.batch()!=null || workspace.batch(audit)!=null || !actor.id().equals(audit.get("client_id"))))
            throw new ResponseStatusException(FORBIDDEN);
        EnergyInput.months(month);
        if (file.getSize()>10000000) throw new ResponseStatusException(org.springframework.http.HttpStatus.valueOf(413),"Bill exceeds 10 MB");
        byte[] raw=file.getBytes();
        if (raw.length<6 || !new String(raw,0,5,java.nio.charset.StandardCharsets.ISO_8859_1).equals("%PDF-")) throw new ResponseStatusException(BAD_REQUEST,old==null?"Only PDF files supported":"Only PDF bills are supported");
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
        if (bills.find(and(eq("audit_id",id),old==null?or(eq("month",month),eq("sha256",hash)):eq("sha256",hash))).first()!=null)
            throw new ResponseStatusException(CONFLICT,old==null?DUPLICATE:hash.equals(old.get("sha256"))
                    ?"This is already the uploaded bill. Confirm or edit its extracted values instead."
                    :"This bill is already uploaded for another month");
        if (old==null) {
            var expected=audit.getList("expected",String.class,List.of());
            if (!expected.contains(month) && db.getCollection("energy_requests").find(and(eq("audit_id",id),eq("months",month))).first()==null)
                throw new ResponseStatusException(BAD_REQUEST,"Month is outside audit or requested period");
            var reserved=db.getCollection("energy_audits").updateOne(and(eq("id",id),eq("expected",expected),
                    eq("start",audit.get("start")),ne("status","deleted")),set("bill_period_locked",true));
            if (reserved.getMatchedCount()==0) throw new ResponseStatusException(CONFLICT,
                    "The audit period changed while this upload was starting. Reload the monthly bill list.");
        }
        var fields=extraction.extract(raw,month,consent);
        grants.scoped(id,actor,SECTION,true);
        String bid=old==null?UUID.randomUUID().toString():old.getString("id");
        String name=Objects.toString(file.getOriginalFilename(),"electricity-bill.pdf").replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1);
        if (name.isBlank() || name.chars().anyMatch(Character::isISOControl)) name="electricity-bill.pdf";
        name=name.substring(0,Math.min(200,name.length()));
        var meta=new Document("audit_id",id);
        if (workspace.batch(audit)!=null) meta.append("is_demo",true).append("demo_batch_id",workspace.batch(audit));
        var fid=files.uploadFromStream(bid,new ByteArrayInputStream(raw),new GridFSUploadOptions().metadata(meta));
        fields.append("file_id",fid.toHexString()).append("confirmed",false).append("sha256",hash).append("filename",name);
        var details=new Document("month",month).append("bill_id",bid).append("after",new Document("file",name));
        String stamp=Instant.now().toString();
        try {
            if (old==null) {
                fields.putAll(meta);
                fields.append("id",bid).append("month",month).append("revision",0).append("created_at",stamp);
                var event=EnergyActivity.event(audit,actor,"Electricity bill uploaded",details,"New electricity bill uploaded");
                activity.insert("energy_bills",fields,event.append("invalidate",true));
            } else {
                var prior=new Document("replaced_at",stamp);
                for (String key : List.of("sha256","file_id","filename","confirmed","confirmed_at")) prior.put(key,old.get(key));
                fields.append("revision",((Number)old.getOrDefault("revision",0)).longValue()+1)
                        .append("replaced_at",stamp).append("replaced_by",actor.id());
                details.append("before",new Document("file",old.get("filename")));
                var mutation=combine(new Document("$set",fields),unset("confirmed_by"),unset("confirmed_at"),push("replacement_history",prior));
                activity.change("energy_bills",current(old),mutation,
                        EnergyActivity.event(audit,actor,"Electricity bill replaced",details,null).append("invalidate",true));
            }
        } catch (RuntimeException error) {
            if (bills.countDocuments(or(eq("file_id",fid.toHexString()),eq("replacement_history.file_id",fid.toHexString())))==0)
                files.delete(fid);
            if (error instanceof MongoWriteException write && write.getCode()==11000) throw new ResponseStatusException(CONFLICT,DUPLICATE);
            throw error;
        }
        var result=bill(id,bid);
        for (String key : List.of("_id","file_id","replacement_history","pendingActivity")) result.remove(key);
        return result;
    }

    @PutMapping("/audits/{id}/bills/{bid}")
    Document confirm(@PathVariable String id,@PathVariable String bid,@RequestAttribute("actor") Actor actor,
                     @RequestBody Map<String,Object> body) {
        var audit=grants.scoped(id,actor,SECTION,true);
        var old=bill(id,bid);
        boolean guided=((Number)audit.getOrDefault("workflow_version",1)).intValue()>=2;
        if ((guided || body.get("sha256")!=null) && !Objects.equals(old.get("sha256"),body.get("sha256")))
            throw new ResponseStatusException(CONFLICT,"The uploaded bill changed. Reload its current extracted values before confirming.");
        if ((guided || body.get("revision")!=null) && (!(body.get("revision") instanceof Integer revision)
                || revision!=((Number)old.getOrDefault("revision",0)).intValue())) throw new ResponseStatusException(CONFLICT,
                "This bill was edited in another window. Reload and review the latest saved values before confirming.");
        if (!(body.get("data") instanceof Map<?,?> raw)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var data=BillData.normalize(raw);
        if (!old.get("month").equals(data.get("month")) || Objects.toString(data.get("provider"),"").isBlank())
            throw new ResponseStatusException(BAD_REQUEST,"Confirm provider and matching consumption month");
        if (guided && (Objects.toString(data.get("account"),"").isBlank() || data.get("kwh")==null || data.get("payable")==null))
            throw new ResponseStatusException(BAD_REQUEST,
                    "Confirm the consumer account, energy (kWh) and bill amount; use zero only when the bill explicitly shows zero");
        var details=new Document("month",data.get("month")).append("bill_id",bid).append("before",old.get("data")).append("after",data);
        boolean changed=!Boolean.TRUE.equals(old.get("confirmed")) || !data.equals(old.get("data"));
        activity.change("energy_bills",current(old),combine(set("data",data),set("confirmed",true),set("confirmed_by",actor.id()),
                set("confirmed_at",Instant.now().toString()),inc("revision",1)),
                EnergyActivity.event(audit,actor,"Electricity bill confirmed",details,null).append("invalidate",changed));
        return new Document("ok",true);
    }
}
