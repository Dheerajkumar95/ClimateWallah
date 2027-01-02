package com.climatewallah.payments;

import java.util.*;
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
final class Payouts extends Secured {
    private final String account;
    Payouts(Billing b,@org.springframework.beans.factory.annotation.Value("${CW_PAY_PREVIEW_X_ACCOUNT:}")String account){super(b);this.account=account;}
    private void enabled(Actor a){a.admin();check(a.manages("payouts"),FORBIDDEN,"Payout management access required.");check(yes(b.policy(),"paid_mode"),CONFLICT);}
    private Document professional(String id){
        return found(b.users.find(and(eq("id",id),in("role","reviewer","auditor"),ne("is_demo",true),eq("demo_batch_id",null))).first());
    }
    private void validate(Document u,List<Document> rows){
        String role=u.getString("role"),id=u.getString("id");boolean energy=role.equals("auditor");
        var ids=rows.stream().map(r->r.getString("project_id")).toList();
        var projects=new HashMap<String,Document>();
        for(var p:b.projects(energy).find(and(in("id",ids),eq(role+"_id",id),ne("is_demo",true),eq("demo_batch_id",null),
                ne("complimentary_submission",true),energy?eq("status","completed"):in("status","certified","rejected")))
                .projection(projection("id assignment_version forwarded_by latest_review_id")))projects.put(p.getString("id"),p);
        var issued=new HashSet<String>();
        if(energy)for(var review:b.energy.getCollection("energy_reviews").find(and(in("audit_id",ids),eq("auditor_id",id),eq("status","issued")))
                .projection(projection("id audit_id")))issued.add(review.getString("audit_id")+":"+review.getString("id"));
        for(var row:rows){
            var p=projects.get(row.get("project_id"));
            check(p!=null&&id.equals(row.get("reviewer_id"))&&"live".equals(row.get("payment_mode","live"))&&!yes(row,"is_demo")
                    &&"INR".equals(row.get("currency","INR"))&&(energy?"energy_audit":"project_review").equals(row.get("kind"))
                    &&number(row,"assignment_version",0)==number(p,"assignment_version",0)
                    &&(energy?issued.contains(p.getString("id")+":"+p.getString("latest_review_id")):id.equals(p.get("forwarded_by",id))),CONFLICT);
        }
    }
    @GetMapping("/admin/portal/earnings")
    List<Document> earnings(@RequestAttribute("actor") Actor a){
        a.admin();
        var rows=b.earnings.find().projection(new Document("_id",0)).sort(new Document("created_at",-1)).limit(2000).into(new ArrayList<>());
        Finance.people(b,rows,"reviewer_id","reviewer");return rows;
    }
    @GetMapping("/admin/portal/payouts")
    List<Document> payouts(@RequestAttribute("actor") Actor a){
        a.admin();
        var rows=b.payouts.find().projection(new Document("_id",0).append("recovery",0)).sort(new Document("created_at",-1)).limit(2000).into(new ArrayList<>());
        Finance.people(b,rows,"reviewer_id","reviewer");return rows;
    }
    @PostMapping("/admin/portal/payouts/earnings/{earning_id}/approve")
    Document approve(@RequestAttribute("actor") Actor a,@PathVariable String earning_id,@RequestBody Document d){
        enabled(a);
        var row=b.earnings.find(and(eq("id",earning_id),eq("status","pending"))).first();check(row!=null,CONFLICT);
        validate(professional(row.getString("reviewer_id")),List.of(row));
        long base=integer(d,"base_paise",1,100000000);
        String reason=str(d,"reason",0,500);check(base==number(row,"base_paise",-1)||!reason.isEmpty(),UNPROCESSABLE_ENTITY);
        long tax=Prices.decimal(row,"gst_rate",0).multiply(BigDecimal.valueOf(base)).movePointLeft(2).setScale(0,RoundingMode.HALF_UP).longValueExact();
        var updated=b.earnings.findOneAndUpdate(and(eq("_id",row.get("_id")),eq("status","pending"),eq("reviewer_id",row.get("reviewer_id"))),
                combine(set("original_base_paise",row.get("base_paise")),set("base_paise",base),set("gst_paise",tax),set("gross_paise",base+tax),
                set("approval_reason",reason),set("status","approved"),set("approved_at",now()),set("approved_by",a.id())),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        check(updated!=null,CONFLICT);updated.remove("_id");
        b.log(a,"earning_approved","earning",earning_id,"Professional earning approved",
                pick(updated,"base_paise gst_rate gst_paise gross_paise original_base_paise approval_reason status approved_at approved_by"));
        b.notify(row.getString("reviewer_id"),"earning-"+earning_id,"Earning approved",rupees(number(updated,"gross_paise",0))+" approved for "
                +(row.get("project_name")==null?row.get("project_id"):row.get("project_name"))+".","success");return updated;
    }
    /** The provider keeps one contact and one account per professional. Saving new bank details removes both references. */
    private String destination(Document credentials,Document user,Document profile,Document bank){
        if(Objects.equals(profile.get("razorpay_key_id"),credentials.get("key_id"))&&profile.get("razorpay_fund_account_id") instanceof String known)return known;
        var person=pick(user,"name email").append("type","vendor").append("reference_id",user.get("id"));
        if(user.get("phone") instanceof String phone&&!phone.isBlank())person.append("contact",phone);
        String contact=str(b.gateway.call(credentials,"contacts",person,null),"id",1,100);
        var fund=new Document("contact_id",contact);
        if(bank.get("upi_id","").isEmpty())fund.append("account_type","bank_account").append("bank_account",
                pick(bank,"ifsc account_number").append("name",bank.get("account_holder_name")));
        else fund.append("account_type","vpa").append("vpa",new Document("address",bank.get("upi_id")));
        String account=str(b.gateway.call(credentials,"fund_accounts",fund,null),"id",1,100);
        check(b.users.updateOne(and(eq("id",user.get("id")),eq("payout_profile.encrypted",profile.get("encrypted"))),
                combine(set("payout_profile.razorpay_key_id",credentials.get("key_id")),set("payout_profile.razorpay_contact_id",contact),
                        set("payout_profile.razorpay_fund_account_id",account))).getMatchedCount()==1,CONFLICT);
        return account;
    }
    static void release(Billing b,String id){
        b.earnings.updateMany(and(eq("payout_id",id),in("status","processing","paid")),
                combine(set("status","approved"),unset("paid_at"),unset("utr"),unset("payout_reserved_at"),unset("payout_id")));
    }
    static void paid(Billing b,Document payout){paid(b,payout,payout.getString("utr"));}
    private static void paid(Billing b,Document payout,String shown){
        b.earnings.updateMany(and(eq("payout_id",payout.get("id")),eq("status","processing")),
                combine(set("status","paid"),set("paid_at",payout.get("paid_at")),set("utr",payout.get("utr"))));
        b.notify(payout.getString("reviewer_id"),"paid-"+payout.get("id"),"Payout completed","Your payout of "+rupees(number(payout,"amount_paise",0))+" has been processed."
                +(payout.get("manual_reference")==null?"":" UTR: "+shown),"success");
    }
    static final Set<String> FAILED=Set.of("failed","cancelled","rejected","reversed");
    static void settle(Billing b,Document e){
        String id=str(e,"reference_id",1,100),provider=str(e,"id",1,100),state=str(e,"status",1,40);
        var row=b.payouts.find(and(eq("id",id),eq("provider","razorpayx"))).first();
        if(row==null)return;
        check("INR".equals(e.get("currency"))&&integer(e,"amount",1,Long.MAX_VALUE)==number(row,"amount_paise",-1)
                &&(row.get("razorpay_payout_id")==null||provider.equals(row.get("razorpay_payout_id"))),CONFLICT);
        check(FAILED.contains(state)||Set.of("processed","queued","pending","processing","scheduled").contains(state),CONFLICT);
        String old=row.getString("status");
        if(!FAILED.contains(old)&&(!old.equals("processed")||state.equals("reversed"))){
            var delta=new Document("status",state).append("razorpay_payout_id",provider).append("updated_at",now());
            if(state.equals("processed"))delta.append("paid_at",now()).append("utr",str(e,"utr",0,100));
            check(b.payouts.updateOne(and(eq("_id",row.get("_id")),eq("status",old),eq("razorpay_payout_id",row.get("razorpay_payout_id"))),
                    new Document("$set",delta)).getMatchedCount()==1,CONFLICT);
        }
        var current=found(b.payouts.find(eq("id",id)).first());
        if("processed".equals(current.get("status")))paid(b,current);
        else if(FAILED.contains(current.get("status"))){
            release(b,id);b.notify(current.getString("reviewer_id"),"failed-"+id,"Payout needs attention","The transfer did not complete. Your earnings are available again.","warning");
        }
    }
    @PostMapping("/admin/portal/payouts")
    Document create(@RequestAttribute("actor") Actor a,@RequestBody Document d){
        enabled(a);
        String uid=str(d,"reviewer_id",1,150),notes=str(d,"notes",0,1000);
        var user=professional(uid);var profile=doc(user,"payout_profile");
        check(profile.get("encrypted") instanceof String,CONFLICT);
        check(d.getOrDefault("earning_ids",List.of()) instanceof List<?> l&&l.size()<=1000&&l.stream().allMatch(String.class::isInstance),UNPROCESSABLE_ENTITY);
        var selected=d.getList("earning_ids",String.class,List.of());
        var selection=new Document("reviewer_id",uid).append("status","approved");
        if(!selected.isEmpty())selection.put("id",new Document("$in",selected));
        var rows=b.earnings.find(selection).limit(1000).into(new ArrayList<>());
        check(!rows.isEmpty()&&(selected.isEmpty()||selected.size()==rows.size()),CONFLICT);
        validate(user,rows);
        boolean automatic=!account.isBlank();
        if(automatic)check(!b.payoutSecret.isBlank()&&b.gateway.transfers(),SERVICE_UNAVAILABLE);
        var ids=rows.stream().map(row->row.getString("id")).toList();
        long amount=0;
        for(var row:rows){
            long n=number(row,"gross_paise",number(row,"base_paise",0));check(n>0,CONFLICT);amount=Math.addExact(amount,n);
        }
        String id=uid();
        var payout=new Document("id",id).append("reviewer_id",uid).append("earning_ids",ids).append("amount_paise",amount)
                .append("notes",d.get("notes")==null?null:notes).append("created_at",now()).append("updated_at",now()).append("created_by",a.id())
                .append("provider",automatic?"razorpayx":"manual").append("status","reserving");
        b.payouts.insertOne(payout);
        boolean attempted=false;
        try{
            check(b.earnings.updateMany(and(eq("reviewer_id",uid),in("id",ids),eq("status","approved")),
                combine(set("status","processing"),set("payout_id",id),set("payout_reserved_at",now()))).getModifiedCount()==ids.size(),CONFLICT);
            validate(user,rows);enabled(a);
            if(automatic){
                var credentials=b.credentials(b.policy());
                var bank=b.open("profile:"+uid,profile.getString("encrypted"));
                String target=destination(credentials,user,profile,bank);
                var request=new Document("account_number",account).append("fund_account_id",target).append("amount",amount)
                        .append("currency","INR").append("mode",bank.get("upi_id","").isEmpty()?"IMPS":"UPI").append("purpose","payout").append("reference_id",id)
                        .append("queue_if_low_balance",true).append("narration","ClimateWallah review");
                check(b.users.find(and(eq("id",uid),eq("payout_profile.encrypted",profile.get("encrypted")))).first()!=null,CONFLICT);
                enabled(a);
                check(b.payouts.updateOne(and(eq("id",id),eq("status","reserving")),combine(set("status","creating"),set("updated_at",now()))).getMatchedCount()==1,CONFLICT);
                attempted=true;
                var reply=b.gateway.call(credentials,"payouts",request,id);
                check(id.equals(reply.get("reference_id")),BAD_GATEWAY);settle(b,reply);
            }else b.payouts.updateOne(eq("id",id),set("status","awaiting_manual_transfer"));
        }catch(RuntimeException ex){
            if(attempted&&!(ex instanceof Gateway.Rejected))b.payouts.updateOne(and(eq("id",id),eq("status","creating")),set("status","needs_reconciliation"));
            else{
                b.payouts.updateOne(eq("id",id),combine(set("status","failed"),set("updated_at",now())));release(b,id);
            }
            if(ex instanceof Gateway.Rejected)throw new ResponseStatusException(BAD_GATEWAY,"The provider refused the transfer. The earnings are available again.");
            throw ex;
        }
        b.log(a,"payout_reserved","payout",id,"Payout reserved",new Document("amount_paise",amount).append("reviewer_id",uid));
        var res=found(b.payouts.find(eq("id",id)).first());res.remove("_id");
        check(!FAILED.contains(res.get("status")),BAD_GATEWAY);
        b.notify(uid,"payout-created-"+id,"Payout initiated","A payout of "+rupees(amount)+" has been initiated.","info");return res;
    }
    @PostMapping("/admin/portal/payouts/{payout_id}/mark-paid")
    Document mark(@RequestAttribute("actor") Actor a,@PathVariable String payout_id,@RequestBody Document d){
        enabled(a);String ref=str(d,"utr",4,100).toUpperCase(Locale.ROOT);
        String shown=str(d,"utr",4,100);
        var p=b.payouts.find(and(eq("id",payout_id),eq("provider","manual"))).first();
        check(p!=null,CONFLICT,"Only pending manual transfers can be confirmed.");
        if(!"processed".equals(p.get("status"))){
            var items=b.earnings.find(and(eq("payout_id",payout_id),eq("status","processing"))).into(new ArrayList<>());
            check(!items.isEmpty()&&items.size()==p.getList("earning_ids",String.class).size(),CONFLICT);
            validate(professional(p.getString("reviewer_id")),items);
            try{
                b.payouts.updateOne(and(eq("id",payout_id),eq("status","awaiting_manual_transfer")),
                        combine(set("status","processed"),set("paid_by",a.id()),set("paid_at",now()),set("utr",ref),set("manual_reference",ref),
                                set("transfer_notes",d.get("notes")==null?null:str(d,"notes",0,1000)),set("updated_at",now())));
            }catch(com.mongodb.MongoWriteException e){throw new ResponseStatusException(CONFLICT);}
        }
        p=found(b.payouts.find(eq("id",payout_id)).first());
        check(ref.equals(p.get("manual_reference"))&&"processed".equals(p.get("status")),CONFLICT);
        paid(b,p,shown);b.log(a,"manual_payout_confirmed","payout",payout_id,"Manual payout confirmed",new Document("utr",ref));return new Document("status","processed");
    }
}
