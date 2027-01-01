package com.climatewallah.payments;

import java.util.*;
import com.climatewallah.platform.web.Letters;
import com.mongodb.client.gridfs.*;
import java.time.*;
import java.math.*;
import java.io.*;
import jakarta.servlet.http.*;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import org.bson.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;
import static com.climatewallah.payments.Billing.*;

@RestController
@Profile("payments-preview")
@RequestMapping("/api")
final class Professionals extends Secured {
    private final Duplicates others;
    Professionals(Billing b,Duplicates others){super(b);this.others=others;}
    private MongoCollection<Document> docs(){return b.db.getCollection("reviewer_documents");}
    private GridFSBucket bucket(){return GridFSBuckets.create(b.db,"professional_files");}
    private static final String PROFILE="id role name public_id organization phone email designation reviewer_status auditor_status requires_subscription reviewer_admin_comment guidelines_accepted_at address city state active created_at experience experience_years qualification specialization specialisation project_types rating_systems max_workload available updated_at bio credential approved_at email_verified registration_source reviewed_at reviewed_by is_demo";
    static Document bank(Document user){
        return pick(doc(user,"payout_profile"),"account_holder_name bank_last4 ifsc upi_masked pan_last4 gstin gst_registered verified updated_at");
    }
    Document file(MultipartFile file,String owner,String type)throws IOException{
        String name=Objects.toString(file.getOriginalFilename(),"");
        check(name.matches("(?i)[^/\\\\\\p{Cntrl}]{1,200}[.](pdf|png|jpg|jpeg|webp)")&&file.getSize()>0&&file.getSize()<=15728640,BAD_REQUEST);
        byte[] bytes=file.getBytes();
        String magic=new String(bytes,0,Math.min(12,bytes.length),java.nio.charset.StandardCharsets.ISO_8859_1);
        String mime=switch(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT)){
            case "pdf" -> magic.startsWith("%PDF-")?"application/pdf":"";
            case "png" -> magic.startsWith("\u0089PNG\r\n\032\n")?"image/png":"";
            case "webp" -> magic.startsWith("RIFF")&&magic.endsWith("WEBP")?"image/webp":"";
            default -> magic.startsWith("\u00ff\u00d8\u00ff")?"image/jpeg":"";
        };
        check(!mime.isEmpty()&&(!type.equals("welcome")||mime.equals("application/pdf")),BAD_REQUEST);
        String id=uid();
        var key=bucket().uploadFromStream(id,new ByteArrayInputStream(bytes),new com.mongodb.client.gridfs.model.GridFSUploadOptions()
                .metadata(new Document("owner",owner).append("type",type)));
        return new Document("id",id).append("key",key).append("original_name",name).append("content_type",mime)
                .append("size",bytes.length).append("uploaded_at",now());
    }
    @PostMapping("/reviewer/onboarding/documents")
    synchronized Document upload(@RequestAttribute("actor") Actor a,@RequestParam String document_type,@RequestParam MultipartFile file)throws IOException{
        a.only("reviewer");var user=b.person(a);
        check(Set.of("pending_documents","changes_requested").contains(user.get("reviewer_status","")),CONFLICT);
        check(Set.of("identity","qualification").contains(document_type),BAD_REQUEST,"Document type must be identity or qualification.");
        var d=file(file,a.id(),document_type).append("reviewer_id",a.id()).append("document_type",document_type).append("status","pending");
        String key=a.id()+"|"+document_type;
        var old=docs().findOneAndReplace(eq("_id",key),d.append("_id",key),new FindOneAndReplaceOptions().upsert(true));
        // A record from before the move can name a file that no longer existed.
        if(old!=null&&old.get("key") instanceof org.bson.types.ObjectId gone&&bucket().find(eq("_id",gone)).first()!=null)bucket().delete(gone);
        d.remove("_id");d.remove("key");return d;
    }
    @PostMapping("/admin/portal/reviewer-welcome-pdf")
    Document welcome(@RequestAttribute("actor") Actor a,@RequestParam MultipartFile file)throws IOException{
        a.admin();var d=file(file,a.id(),"welcome").append("filename",file.getOriginalFilename()).append("created_by",a.id()).append("created_at",now());
        b.db.getCollection("reviewer_welcome_attachments").insertOne(d);return pick(d,"id filename content_type created_at created_by");
    }
    void erase(Document d){bucket().delete(d.getObjectId("key"));}
    ResponseEntity<byte[]> download(Document d){
        var f=bucket().find(and(eq("_id",d.get("key")),eq("filename",d.get("id")),eq("metadata.owner",d.get("reviewer_id")))).first();
        check(f!=null&&f.getLength()<=15728640,NOT_FOUND);
        var bytes=new ByteArrayOutputStream();bucket().downloadToStream(f.getObjectId(),bytes);
        return ResponseEntity.ok().header("Content-Type",d.getString("content_type")).header("X-Content-Type-Options","nosniff")
                .header("Content-Security-Policy","sandbox").header("Content-Disposition",org.springframework.http.ContentDisposition.inline()
                        .filename(Objects.toString(d.get("original_name"),"document"),java.nio.charset.StandardCharsets.UTF_8).build().toString()).body(bytes.toByteArray());
    }
    @GetMapping("/reviewer/documents/{document_id}")
    ResponseEntity<byte[]> mine(@RequestAttribute("actor") Actor a,@PathVariable String document_id){
        a.only("reviewer");return download(found(docs().find(and(eq("id",document_id),eq("reviewer_id",a.id()))).first()));
    }
    @GetMapping("/admin/portal/reviewer-documents/{document_id}")
    ResponseEntity<byte[]> adminFile(@RequestAttribute("actor") Actor a,@PathVariable String document_id){
        a.admin();return download(found(docs().find(eq("id",document_id)).first()));
    }
    private boolean complete(String id){
        return docs().distinct("document_type",eq("reviewer_id",id),String.class).into(new HashSet<>()).containsAll(List.of("identity","qualification"));
    }
    @PostMapping("/reviewer/onboarding/submit")
    synchronized Document submit(@RequestAttribute("actor") Actor a,@RequestBody Document data){
        a.only("reviewer");
        check(yes(data,"guidelines_accepted")&&yes(data,"declaration_accepted")&&complete(a.id()),BAD_REQUEST);
        String at=now();
        check(b.users.updateOne(and(eq("id",a.id()),eq("role","reviewer"),in("reviewer_status","pending_documents","changes_requested")),
                combine(set("reviewer_status","pending_review"),set("guidelines_accepted_at",at),set("updated_at",at))).getModifiedCount()==1,CONFLICT);
        b.db.getCollection("reviewer_applications").updateOne(eq("reviewer_id",a.id()),combine(setOnInsert("id",uid()),setOnInsert("created_at",at),
                set("status","pending_review"),set("submitted_at",at),set("updated_at",at)),new UpdateOptions().upsert(true));
        return new Document("status","pending_review").append("message","Your profile is pending admin verification.");
    }
    @GetMapping("/admin/portal/reviewer-applications")
    List<Document> applications(@RequestAttribute("actor") Actor a){
        a.admin();
        var list=b.users.find(eq("role","reviewer")).projection(projection(PROFILE+" subscription payout_profile"))
                .sort(new Document("created_at",-1)).limit(1000).into(new ArrayList<>());
        var files=new HashMap<String,List<Document>>();var policy=b.policy();
        for(var d:docs().find(in("reviewer_id",list.stream().map(u->u.getString("id")).toList())).projection(new Document("_id",0).append("key",0)))
            files.computeIfAbsent(d.getString("reviewer_id"),k->new ArrayList<>()).add(d);
        for(var u:list){
            u.put("payout_profile",bank(u));u.put("documents",files.getOrDefault(u.getString("id"),List.of()));
            u.put("subscription_state",Prices.subscription(u,!yes(u,"requires_subscription")));
        }
        return list;
    }
    @PostMapping("/admin/portal/reviewer-applications/{reviewer_id}/decision")
    synchronized Document decide(@RequestAttribute("actor") Actor a,@PathVariable String reviewer_id,@RequestBody Document data){
        a.admin();
        var u=found(b.users.find(and(eq("id",reviewer_id),eq("role","reviewer"))).first());
        String action=str(data,"decision",1,30),comment=str(data,"comment",0,2000);
        check(Set.of("approved","changes_requested","rejected","suspended").contains(action),UNPROCESSABLE_ENTITY);
        if(action.equals("approved")&&yes(u,"requires_subscription"))
            check(complete(reviewer_id)&&u.get("guidelines_accepted_at")!=null&&Set.of("pending_review","suspended").contains(u.get("reviewer_status","")),CONFLICT);
        if(action.equals("approved"))Kyc.finished(b,reviewer_id);
        String message=str(data,"welcome_message",0,4000);
        String welcome=str(data,"welcome_pdf_id",0,100);
        var greeting=welcome.isBlank()?null:found(b.db.getCollection("reviewer_welcome_attachments").find(eq("id",welcome)).first());
        String at=now();
        check(b.users.updateOne(and(eq("_id",u.get("_id")),eq("reviewer_status",u.get("reviewer_status"))),
                combine(set("reviewer_status",action),set("reviewer_admin_comment",comment),set("reviewed_at",at),set("reviewed_by",a.id()),set("updated_at",at))).getMatchedCount()==1,CONFLICT);
        var changes=combine(set("status",action),set("reviewed_by",a.id()),set("reviewed_at",at),set("updated_at",at));
        b.db.getCollection("reviewer_applications").updateOne(eq("reviewer_id",reviewer_id),combine(changes,set("comment",comment),
                set("welcome_pdf_id",welcome),set("welcome_message",message)));
        docs().updateMany(eq("reviewer_id",reviewer_id),changes);
        b.log(a,"reviewer_"+action,"reviewer",reviewer_id,"Reviewer profile "+action.replace('_',' '),new Document("decision",action));
        b.notify(reviewer_id,"decision-"+uid(),"Reviewer profile update",comment.isEmpty()?"Your reviewer profile is "+action.replace('_',' ')+".":comment,
                switch(action){case "approved"->"success";case "changes_requested"->"warning";default->"error";});
        tell(u,action,comment,message,greeting);
        return new Document("status",action);
    }
    /** The applicant may not sign in before the approval, so the decision also goes out by mail. */
    private void tell(Document u,String action,String comment,String welcome,Document file){
        String key="reviewer-decision-"+uid(),state=action.replace('_',' '),id=u.getString("id");
        if(!action.equals("approved")){
            String text=comment.isEmpty()?"Your reviewer profile is "+state+".":comment;
            b.letters.post(key,id,"ClimateWallah reviewer profile update",new Letters.Body(text,
                    Letters.message("Your reviewer profile is {}.",state).html()+Letters.message(comment).html()),false);
            return;
        }
        String name=Objects.toString(u.get("name"),"").isBlank()?"Reviewer":u.getString("name"),code=Objects.toString(u.get("public_id"),"Your reviewer ID"),
                login=b.letters.mailer().site()+"/portal/login",
                words=!welcome.isEmpty()?welcome:!comment.isEmpty()?comment:"Welcome to the ClimateWallah reviewer network.";
        var body=new Letters.Body("Hello "+name+",\n\nYour ClimateWallah reviewer account has been approved.\n\nReviewer ID: "+code+"\nRegistered email: "+u.get("email")
                +"\nLogin: "+login+"\n\n"+words+"\n\nUse your registration password to sign in. For security, passwords are never sent by email.",
                "<h2>Reviewer account approved</h2>"+Letters.message("Hello "+name+",").html()+Letters.message(words).html()
                +Letters.message("Reviewer ID: {}",code).html()+Letters.message("Registered email: {}",u.get("email")).html()+"<p>Login: <a href='"+login+"'>"+login+"</a></p>"
                +"<p>Use your registration password to sign in. For security, your password is not included in this email.</p>");
        b.letters.post(key,id,"ClimateWallah reviewer account approved",body,false,file==null?null:new Document("bucket","professional_files").append("id",file.get("key"))
                .append("name",Objects.toString(file.get("filename"),"Reviewer-Welcome.pdf")).append("type","application/pdf"));
    }
    @PutMapping("/reviewer/payout-profile")
    synchronized Document profile(@RequestAttribute("actor") Actor a,@RequestBody Document data){
        a.only("reviewer","auditor");a.external();
        check(b.db.getCollection("professional_kyc").countDocuments(and(eq("_id",a.id()),eq("status","under_review")))==0,CONFLICT,
                "Your verification is being checked. Bank details cannot change until the decision.");
        String holder=str(data,"account_holder_name",0,150),account=str(data,"account_number",0,40).replaceAll("\\s",""),
                again=str(data,"confirm_account_number",0,40).replaceAll("\\s",""),ifsc=str(data,"ifsc",0,40).toUpperCase(Locale.ROOT),
                upi=str(data,"upi_id",0,128).toLowerCase(Locale.ROOT),pan=str(data,"pan",0,40).toUpperCase(Locale.ROOT),
                gst=str(data,"gstin",0,40).toUpperCase(Locale.ROOT);
        check(holder.length()>=2,BAD_REQUEST,"Enter the account holder's full name.");
        check(upi.isEmpty()||upi.matches("[a-z0-9._-]{2,}@[a-z]{2,}"),BAD_REQUEST,"Enter a valid UPI ID.");
        if(upi.isEmpty()||!account.isEmpty()){
            check(!account.isEmpty()&&!again.isEmpty()&&!ifsc.isEmpty(),BAD_REQUEST,"Provide bank account details or a UPI ID.");
            check(account.equals(again),BAD_REQUEST,"Bank account numbers do not match.");
            check(account.matches("[0-9]{8,20}"),BAD_REQUEST,"Bank account number must contain 8 to 20 digits.");
            check(ifsc.matches("[A-Z]{4}0[A-Z0-9]{6}"),BAD_REQUEST,"Enter a valid IFSC code.");
        }
        check(pan.isEmpty()||pan.matches("[A-Z]{5}[0-9]{4}[A-Z]"),BAD_REQUEST,"Enter a valid PAN.");
        check(!yes(data,"gst_registered")||!gst.isEmpty(),BAD_REQUEST,"GSTIN is required when GST registration is enabled.");
        check(gst.isEmpty()||gst.matches("[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]"),BAD_REQUEST,"Enter a valid GSTIN.");
        var d=new Document("account_holder_name",holder).append("bank_last4",account.isEmpty()?null:account.substring(account.length()-4))
                .append("ifsc",ifsc.isEmpty()?null:ifsc).append("upi_masked",upi.isEmpty()?null:upi.substring(0,2)+"***"+upi.substring(upi.indexOf('@')))
                .append("pan_last4",pan.isEmpty()?null:pan.substring(6)).append("gstin",gst.isEmpty()?null:gst).append("gst_registered",yes(data,"gst_registered"))
                .append("verified",false).append("updated_at",now());
        var secret=pick(d,"account_holder_name ifsc gstin gst_registered").append("account_number",account).append("pan",pan).append("upi_id",upi);
        others.refuseBank(a.id(),secret);
        d.put("encrypted",b.seal("profile:"+a.id(),secret));
        check(b.users.updateOne(and(eq("id",a.id()),eq("role",a.role())),combine(set("payout_profile",d),set("updated_at",now()))).getMatchedCount()==1,NOT_FOUND);
        d.remove("encrypted");return d;
    }
    @GetMapping("/reviewer/account")
    Document account(@RequestAttribute("actor") Actor a){
        a.only("reviewer","auditor");var user=b.person(a);
        var plan=new Prices(b).professional(a);
        var profile=pick(user,PROFILE).append("reviewer_status",user.get(a.role()+"_status")).append("payout_profile",bank(user))
                .append("requires_subscription",!yes(plan,"complimentary")).append("complimentary",yes(plan,"complimentary"));
        if(user.get("subscription")!=null)profile.append("subscription",user.get("subscription"));
        var filter=eq("reviewer_id",a.id());
        var portfolio=Outcomes.metrics(b,a);
        var totals=new Document("available_paise",0).append("paid_paise",0).append("pending_paise",0).append("processing_paise",0)
                .append("projects_completed",portfolio.get("completed"));
        for(var g:b.earnings.aggregate(List.of(Aggregates.match(filter),
                Document.parse("{$group:{_id:'$status',amount:{$sum:{$ifNull:['$gross_paise','$base_paise']}}}}"))))
            totals.put(("approved".equals(g.get("_id"))?"available":g.getString("_id"))+"_paise",g.get("amount"));
        return pick(plan,"period limit").append("usage",plan.get("used")).append("limits_enabled",yes(plan,"paid")&&!a.demo())
                .append("plan_quote",plan.get("quote")).append("profile",profile).append("subscription",Prices.subscription(user,yes(plan,"complimentary")))
                .append("portfolio",portfolio).append("earning_totals",totals).append("payout_profile",bank(user))
                .append("documents",docs().find(filter).projection(new Document("_id",0).append("key",0)).limit(50).into(new ArrayList<>()))
                .append("earnings",b.earnings.find(filter).projection(new Document("_id",0)).sort(new Document("created_at",-1)).limit(500).into(new ArrayList<>()))
                .append("payouts",b.payouts.find(filter).projection(projection("id amount_paise status utr created_at paid_at")).sort(new Document("created_at",-1)).limit(50).into(new ArrayList<>()));
    }
}
