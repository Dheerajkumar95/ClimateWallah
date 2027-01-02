package com.climatewallah.payments;

import java.util.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import static com.mongodb.client.model.Filters.*;
import static com.climatewallah.payments.Billing.*;
import static org.springframework.http.HttpStatus.*;

/** The documents and questions of the verification form. A full administrator adds certifications and decides what is mandatory. */
@RestController
@Profile("payments-preview")
@RequestMapping("/api/admin/portal")
final class KycFields extends Secured {
    static final List<String> ROLES=List.of("reviewer","auditor");
    private static final String VIEW="id label help kind roles required active details system order";
    private final MongoCollection<Document> fields;
    private final SmsCodes sms;

    KycFields(Billing b,SmsCodes sms) {
        super(b);
        this.sms=sms;
        fields=b.db.getCollection("kyc_fields");
        com.climatewallah.platform.web.Indexes.unique(fields,new Document("id",1),null);
        int order=0;
        for (var row:List.of(
                standard("photo","Passport-size photo","A recent photo of your face on a plain background.",false),
                standard("identity","Proof of identity","Masked Aadhaar, passport, driving licence or voter ID.",true),
                standard("pan","PAN card","Required for Indian citizens.",true),
                standard("class_10","Class 10 marksheet or certificate","",true),
                standard("class_12","Class 12 or diploma marksheet or certificate","",true),
                standard("graduation","Graduation degree or certificate","The degree that qualifies you for this work.",true),
                standard("experience","Experience certificate","A letter from an employer or client.",false),
                standard("bank_proof","Cancelled cheque or first page of the passbook","It must show the name and the account number.",false)))
            fields.updateOne(eq("id",row.get("id")),new Document("$setOnInsert",row.append("order",order++)),new UpdateOptions().upsert(true));
    }

    private static Document standard(String id,String label,String help,boolean required) {
        return new Document("id",id).append("label",label).append("help",help).append("kind","document").append("roles",ROLES)
                .append("required",required).append("active",true).append("details",false).append("system",true);
    }

    List<Document> of(String role) {
        return fields.find(and(eq("active",true),eq("roles",role))).projection(projection(VIEW)).sort(new Document("order",1).append("label",1)).into(new ArrayList<>());
    }

    private static Document read(Document data) {
        String label=str(data,"label",2,120),kind=str(data,"kind",1,20);
        check(Set.of("document","text").contains(kind),UNPROCESSABLE_ENTITY);
        check(data.get("roles") instanceof List<?> roles && !roles.isEmpty() && ROLES.containsAll(roles),BAD_REQUEST,"Choose reviewer, auditor or both.");
        var chosen=ROLES.stream().filter(((List<?>)data.get("roles"))::contains).toList();
        for (String flag:List.of("required","active","details")) check(data.get(flag) instanceof Boolean,UNPROCESSABLE_ENTITY);
        return new Document("label",label).append("help",str(data,"help",0,300)).append("kind",kind).append("roles",chosen)
                .append("required",yes(data,"required")).append("active",yes(data,"active")).append("details",kind.equals("document") && yes(data,"details"));
    }

    private static void full(Actor a) {
        a.admin();
        check(!a.delegated(),FORBIDDEN,"Only a Super Admin can change this.");
    }

    private List<Document> all() { return fields.find().projection(projection(VIEW)).sort(new Document("order",1).append("label",1)).into(new ArrayList<>()); }

    @GetMapping("/professional-kyc-fields")
    List<Document> list(@RequestAttribute("actor") Actor a) { full(a); return all(); }

    @PostMapping("/professional-kyc-fields")
    synchronized List<Document> add(@RequestAttribute("actor") Actor a,@RequestBody Document data) {
        full(a);
        var row=read(data);
        check(fields.countDocuments()<60,CONFLICT,"The form already has 60 fields.");
        check(all().stream().noneMatch(f -> f.getString("label").equalsIgnoreCase(row.getString("label"))),CONFLICT,"A field with this name already exists.");
        String id="custom_"+uid().replace("-","").substring(0,16);
        fields.insertOne(row.append("id",id).append("system",false).append("order",100).append("created_at",now()).append("created_by",a.id()));
        b.log(a,"kyc_field_added","kyc_field",id,"Verification field added: "+row.get("label"),pick(row,"label kind roles required active details"));
        return all();
    }

    @PutMapping("/professional-kyc-fields/{id}")
    synchronized List<Document> change(@RequestAttribute("actor") Actor a,@PathVariable String id,@RequestBody Document data) {
        full(a);
        var old=found(fields.find(eq("id",id)).first());
        var row=read(data);
        check(row.get("kind").equals(old.get("kind")),CONFLICT,"The type of a field cannot change. Add a new field instead.");
        check(!id.equals("identity") || yes(row,"required") && yes(row,"active") && row.get("roles").equals(ROLES),CONFLICT,"Proof of identity is always mandatory.");
        check(all().stream().noneMatch(f -> !f.get("id").equals(id) && f.getString("label").equalsIgnoreCase(row.getString("label"))),CONFLICT,"A field with this name already exists.");
        if (yes(old,"system")) row.put("details",false);
        fields.updateOne(eq("id",id),new Document("$set",row.append("updated_at",now()).append("updated_by",a.id())));
        b.log(a,"kyc_field_changed","kyc_field",id,"Verification field changed: "+row.get("label"),new Document("before",pick(old,"label help roles required active details"))
                .append("after",pick(row,"label help roles required active details")));
        return all();
    }

    @GetMapping("/professional-sms")
    Document sms(@RequestAttribute("actor") Actor a) { full(a); return sms.view(); }

    @PutMapping("/professional-sms")
    Document saveSms(@RequestAttribute("actor") Actor a,@RequestBody Document data) { full(a); return sms.save(a,data); }
}
