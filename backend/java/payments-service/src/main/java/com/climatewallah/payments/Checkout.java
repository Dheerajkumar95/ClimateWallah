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

import org.springframework.beans.factory.annotation.Value;

@org.springframework.stereotype.Component
@Profile("payments-preview")
final class Checkout {
    /** Captured payments. The last two were received but gave the customer nothing yet. */
    static final List<String> REFUNDABLE=List.of("paid","needs_reconciliation","apply_failed");
    private static final String PLAN_CHANGED="Your plan has changed. Refresh your account before paying.";
    final Billing b;
    private final int aiPort;
    private final String token;
    Checkout(Billing b,@Value("${CW_AI_BRIDGE_PORT:18912}")int aiPort,@Value("${CW_AI_BRIDGE_TOKEN:}")String token){
        this.b=b;this.aiPort=aiPort;this.token=token;
    }
    private void readiness(Document p,boolean energy){
        if(energy){
            if(number(p,"workflow_version",1)<2)return;
            check(token.length()>=32,SERVICE_UNAVAILABLE);
            var audit=pick(p,"id client_id auditor_id workflow_version area start expected status form input_revision");
            audit.putIfAbsent("input_revision",0);
            var bills=b.energy.getCollection("energy_bills").find(eq("audit_id",p.get("id")))
                    .projection(projection("id audit_id month confirmed sha256 data")).limit(301).into(new ArrayList<>());
            var data=new Document("audit",audit).append("actor",new Document("id",p.get("client_id")).append("role","client"))
                    .append("consent",false).append("reference",p.get("id")).append("eventId",uid()).append("revision",audit.get("input_revision"))
                    .append("rules",List.of()).append("bills",bills);
            var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+aiPort+"/internal/v1/review"))
                    .timeout(Duration.ofSeconds(15)).header("Authorization","Bearer "+token).header("Content-Type","application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(data.toJson())).build();
            try{
                var res=java.net.http.HttpClient.newHttpClient().send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
                check(res.statusCode()==200&&yes(doc(Document.parse(res.body()),"analysis"),"complete"),BAD_REQUEST,
                        "Complete the audit form and confirm every energy bill before paying.");
            }catch(InterruptedException e){Thread.currentThread().interrupt();throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
            catch(IOException e){throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
            return;
        }
        var categories=doc(p,"template_snapshot").getList("categories",Document.class,List.of());
        check(!categories.isEmpty(),CONFLICT);
        var stages=p.getList("evidence_stages",String.class,List.of(p.get("evidence_stage","")));
        for(var c:categories)for(var row:c.getList("criteria",Document.class,List.of())){
            String key=row.getString("id");var response=doc(doc(p,"responses"),key);
            if(!yes(row,"evidence_required")||(!yes(row,"mandatory")&&number(response,"claimed_points",0)==0))continue;
            for(String stage:stages){
                var files=doc(p,"evidence").getList(key,Document.class,List.of()).stream()
                        .filter(f->stage.equals(f.get("stage"))&&!"rejected".equals(f.get("status"))).toList();
                var labels=doc(row,"documents").getList(stage,String.class,List.of());
                check(!files.isEmpty()||!labels.isEmpty()&&labels.stream().allMatch(x->x.startsWith("? ")),CONFLICT);
                for(var label:labels)if(label.startsWith("! ")||label.startsWith("? ")&&doc(response,"exceptions").get(label,"").isBlank())
                    check(files.stream().anyMatch(f->label.equals(f.get("document"))),CONFLICT);
            }
        }
    }
    static Document response(Document row){
        return pick(row,"provider currency quote").append("transaction_id",row.get("transaction_id")).append("key_id",row.get("key_id")).append("order_id",row.get("provider_order_id"))
                .append("amount",row.get("amount_paise")).append("internal_id",row.get("id"));
    }
    Document create(Actor a,Document input,String pid,boolean energy){
        a.external();
        check("razorpay".equals(input.getOrDefault("method","razorpay")),UNPROCESSABLE_ENTITY);
        var s=b.policy();check(yes(s,"paid_mode"),CONFLICT);
        var u=b.person(a);check(!yes(u,"is_demo")&&u.get("demo_batch_id")==null,FORBIDDEN);
        String kind,key;Document quote;
        if(pid==null){
            a.only("reviewer","auditor");kind=a.role()+"_monthly_plan";
            quote=Prices.plan(s,u);
            String previous=doc(u,"subscription").getString("order_id");
            check(!yes(quote,"complimentary"),CONFLICT,"Complimentary access is active.");
            check("approved".equals(u.get(a.role()+"_status")),CONFLICT,"Admin approval is required before plan purchase.");
            check(integer(input,"expected_days",1,366)==number(quote,"plan_days",0)
                    &&integer(input,"expected_limit",0,100000000)==number(quote,"limit",-1)
                    &&Objects.equals(input.get("previous_order"),previous),CONFLICT,PLAN_CHANGED);
            quote.append("previous_order",previous);key=kind+":"+a.id()+":"+previous;
        }else{
            a.only("client");kind="client_review_fee";
            String service=input.get("service","standard");
            check(Set.of("standard","expert").contains(service),UNPROCESSABLE_ENTITY);
            boolean expert=service.equals("expert");
            var p=found(b.projects(energy).find(and(eq("id",pid),eq("client_id",a.id()),ne("status","deleted"))).first());
            check(!yes(p,"is_demo")&&p.get("demo_batch_id")==null,FORBIDDEN);
            check("draft".equals(p.get("status"))||!energy&&!expert&&"changes_requested".equals(p.get("status")),CONFLICT);
            boolean assigned=p.get(energy?"auditor_id":"reviewer_id")!=null;
            check(!Set.of("paid","demo_waived").contains(doc(p,"review_payment").get("status",""))&&!yes(p,"complimentary_submission")
                    &&!yes(doc(p,"expert_request"),"complimentary"),CONFLICT);
            if(expert)check(!assigned&&p.get("expert_request")==null&&!yes(p,"under_configuration")&&!yes(doc(p,"template_snapshot"),"under_configuration"),CONFLICT);
            else if(!assigned){check(p.get("expert_request")==null,CONFLICT);readiness(p,energy);}
            quote=Prices.service(b,s,p,energy,expert);
            key="client:"+a.id()+":"+quote.get("product")+":"+pid;
        }
        long amount=number(quote,"total_paise",0);
        check(amount>0&&input.get("expected_paise")!=null&&amount==integer(input,"expected_paise",Long.MIN_VALUE,Long.MAX_VALUE),CONFLICT,
                pid==null?PLAN_CHANGED:"Pricing changed. Refresh the quote before paying.");
        check(yes(Prices.methods(s),"razorpay_enabled"),SERVICE_UNAVAILABLE);
        var creds=b.credentials(s);
        var existing=b.orders.find(eq("request_key",key)).first();
        if(existing!=null){
            check(Set.of("created","failed").contains(existing.get("status"))&&quote.toJson().equals(doc(existing,"quote").toJson())
                    &&Objects.equals(existing.get("key_id"),creds.get("key_id")),CONFLICT);
            return response(existing).append("key_id",creds.get("key_id"));
        }
        String id=uid();
        var row=new Document("id",id).append("owner_id",a.id()).append("kind",kind).append("project_id",pid)
                .append("request_key",key).append("gateway_revision",doc(s,"gateway").get("revision")).append("key_id",creds.get("key_id"))
                .append("currency","INR").append("amount_paise",amount).append("quote",quote).append("provider","razorpay")
                .append("created_at",now()).append("updated_at",now()).append("status","creating");
        try{b.orders.insertOne(row);}catch(com.mongodb.MongoWriteException e){throw new ResponseStatusException(CONFLICT);}
        try{
            var current=b.policy();
            check(Objects.equals(s.get("gateway"),current.get("gateway"))&&Objects.equals(s.get("price_revision"),current.get("price_revision")),CONFLICT);
            var order=b.gateway.call(creds,"orders",new Document("amount",amount).append("currency","INR").append("receipt",id),null);
            String provider=str(order,"id",1,100);
            check(provider.matches("order_[a-zA-Z0-9]+")&&amount==number(order,"amount",-1)&&"INR".equals(order.get("currency"))
                    &&id.equals(order.get("receipt")),BAD_GATEWAY);
            var result=b.orders.findOneAndUpdate(and(eq("id",id),eq("status","creating")),
                    combine(set("provider_order_id",provider),set("razorpay_order_id",provider),set("status","created"),set("updated_at",now())),
                    new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
            return response(found(result)).append("key_id",creds.get("key_id"));
        }catch(RuntimeException e){
            b.orders.updateOne(and(eq("id",id),eq("status","creating")),combine(set("status","create_failed"),unset("request_key")));throw e;
        }
    }
    void verify(Actor a,Document data){
        a.external();
        String oid=str(data,"razorpay_order_id",1,100),pid=str(data,"razorpay_payment_id",1,100);
        check(pid.matches("pay_[a-zA-Z0-9]+"),BAD_REQUEST);
        var o=found(b.orders.find(and(eq("owner_id",a.id()),eq("provider_order_id",oid),eq("kind",a.role().equals("client")?"client_review_fee":a.role()+"_monthly_plan"))).first());
        var c=b.credentials(b.policy());
        check(o.get("key_id")==null||Objects.equals(c.get("key_id"),o.get("key_id")),CONFLICT);
        Gateway.verify(c.getString("key_secret"),Gateway.bytes(o.getString("provider_order_id")+"|"+pid),str(data,"razorpay_signature",64,64));
        var entity=b.gateway.call(c,"payments/"+pid,null,null);
        check(pid.equals(entity.get("id")),CONFLICT);capture(o,entity);
        check("paid".equals(found(b.orders.find(eq("id",o.get("id"))).first()).get("status")),CONFLICT,
                "Payment received after this checkout was closed. Do not pay again. Contact support.");
    }
    void capture(Document order,Document entity){
        String payment=str(entity,"id",1,100),id=order.getString("id");
        check(payment.matches("pay_[a-zA-Z0-9]+")&&"captured".equals(entity.get("status"))&&"INR".equals(entity.get("currency"))
                &&"INR".equals(order.get("currency"))&&order.getString("provider_order_id").equals(entity.get("order_id"))
                &&integer(entity,"amount",1,Long.MAX_VALUE)==number(order,"amount_paise",0),CONFLICT);
        if("cancelled".equals(order.get("status"))){
            if(payment.equals(order.get("transaction_id")))return;
            b.orders.updateOne(and(eq("id",id),eq("status","cancelled")),combine(set("status","needs_reconciliation"),
                    set("transaction_id",payment),set("updated_at",now())));
            return;
        }
        if("paid".equals(order.get("status"))){check(payment.equals(order.get("transaction_id")),CONFLICT);return;}
        if("needs_reconciliation".equals(order.get("status"))&&payment.equals(order.get("transaction_id")))return;
        String at=order.get("capture_time",now());
        var guard=and(eq("id",id),or(in("status","created","failed"),and(eq("status","apply_failed"),eq("transaction_id",payment)),
                and(eq("status","applying"),eq("transaction_id",payment),lt("updated_at",Instant.now().minusSeconds(120).toString()))));
        String attempt=uid();
        try{
            check(b.orders.updateOne(guard,combine(set("status","applying"),set("transaction_id",payment),set("payment_id",payment),set("razorpay_payment_id",payment),set("capture_time",at),
                    set("updated_at",now()),set("attempt",attempt))).getMatchedCount()==1,CONFLICT);
        }catch(com.mongodb.MongoWriteException e){throw new ResponseStatusException(CONFLICT);}
        var lease=and(eq("id",id),eq("status","applying"),eq("attempt",attempt));
        try{
            var quote=doc(order,"quote");
            String owner=order.getString("owner_id");
            var u=found(b.users.find(and(eq("id",owner),ne("active",false),ne("is_demo",true),eq("demo_batch_id",null))).first());
            var patch=new Document("status","paid").append("provider","razorpay").append("transaction_id",payment)
                    .append("payment_id",payment).append("order_id",order.get("provider_order_id")).append("mode","live");
            if("client_review_fee".equals(order.get("kind"))){
                check("client".equals(u.get("role")),CONFLICT);
                var match=and(eq("id",order.get("project_id")),eq("client_id",owner),ne("status","deleted"),ne("is_demo",true),eq("demo_batch_id",null),
                        or(ne("review_payment.status","paid"),eq("review_payment.payment_id",payment)));
                patch.append("display_status","Paid").append("quote",quote).append("paid_at",at);
                check(b.projects("energy".equals(quote.get("product"))).updateOne(match,combine(set("review_payment",patch),set("updated_at",now()))).getMatchedCount()==1,CONFLICT);
            }else if(!u.getList("applied_plan_orders",String.class,List.of()).contains(id)){
                check((u.getString("role")+"_monthly_plan").equals(order.get("kind")),CONFLICT);
                var previous=doc(u,"subscription");
                check(Objects.equals(previous.get("order_id"),quote.get("previous_order")),CONFLICT);
                boolean extend=yes(Prices.subscription(u,false),"active");
                var start=Instant.parse(extend?previous.getString("ends_at"):at);
                patch.append("status","active").append("starts_at",extend?previous.get("starts_at",at):at)
                        .append("ends_at",start.plus(Duration.ofDays(integer(quote,"plan_days",1,366))).toString()).append("extended_at",extend?at:null).append("updated_at",at);
                check(b.users.updateOne(and(eq("_id",u.get("_id")),ne("applied_plan_orders",id),eq("subscription",u.get("subscription"))),
                        combine(set("subscription",patch),set("requires_subscription",true),set("updated_at",at),addToSet("applied_plan_orders",id))).getMatchedCount()==1,CONFLICT);
                b.notify(owner,"plan-"+id,"Professional plan activated","Your plan is active until "+patch.getString("ends_at").substring(0,10)+".","success");
            }
            String invoice="CW-"+at.substring(0,7).replace("-","")+"-"+id.replace("-","").toUpperCase(Locale.ROOT);
            check(b.orders.updateOne(lease,combine(set("status","paid"),set("paid_at",at),set("invoice_number",invoice),
                    set("updated_at",now()),unset("attempt"),unset("recovery"),unset("request_key"))).getMatchedCount()==1,CONFLICT);
            b.notify(owner,"receipt-"+id,"Payment receipt ready","Payment successful. Receipt "+invoice+" is now available in your account.","success");
        }catch(RuntimeException e){b.orders.updateOne(lease,combine(set("status","apply_failed"),set("updated_at",now())));throw e;}
    }
    static String providerOrder(Document order){return Objects.toString(order.get("provider_order_id"),Objects.toString(order.get("razorpay_order_id"),""));}
    /** Takes over the state of a requested refund whose answer or event was lost. Returns false if the provider has no such refund. */
    boolean syncRefund(Document credentials,Document order){
        var open=doc(order,"refund_request");
        for(var item:Recovery.items(b.gateway.call(credentials,"payments/"+order.getString("transaction_id")+"/refunds?count=100",null,null))){
            if(!(open.get("provider_id")==null?Objects.equals(open.get("request_id"),item.get("receipt")):open.get("provider_id").equals(item.get("id"))))continue;
            switch(item.get("status","")){
                case "processed"->refund(item);
                case "failed"->refundFailed(item);
                default->b.orders.updateOne(and(eq("_id",order.get("_id")),eq("refund_request.request_id",open.get("request_id"))),
                        combine(set("refund_request.provider_id",str(item,"id",1,100)),set("refund_request.status","pending")));
            }
            return true;
        }
        return false;
    }
    void refundFailed(Document e){
        String rid=str(e,"id",1,100),pid=str(e,"payment_id",1,100);
        check("failed".equals(e.get("status"))&&"INR".equals(e.get("currency")),BAD_REQUEST);
        var match=and(in("status",REFUNDABLE),eq("transaction_id",pid),or(eq("refund_request.provider_id",rid),
                and(eq("refund_request.provider_id",null),eq("refund_request.request_id",Objects.toString(e.get("receipt"),"-")))),
                eq("refund_request.amount_paise",integer(e,"amount",1,Long.MAX_VALUE)));
        var row=b.orders.findOneAndUpdate(match,combine(unset("refund_request"),addToSet("failed_refunds",rid)));
        if(row!=null&&doc(row,"refund_request").get("by") instanceof String by)
            b.notify(by,"refund-failed-"+rid,"Refund failed","The payment provider could not complete the refund of "+rupees(integer(e,"amount",1,Long.MAX_VALUE))
                    +" for order "+row.get("id")+". Check it with the provider before you try again.","error");
    }
    void refund(Document e){
        check(e.get("id") instanceof String i&&!i.isBlank()&&e.get("payment_id") instanceof String p&&!p.isBlank()&&number(e,"amount",0)>0
                &&"processed".equals(e.get("status"))&&"INR".equals(e.get("currency")),BAD_REQUEST,"Invalid processed refund.");
        String rid=str(e,"id",1,100),pid=str(e,"payment_id",1,100);
        long amount=integer(e,"amount",1,Long.MAX_VALUE);
        var o=b.orders.find(and(eq("transaction_id",pid),in("status",REFUNDABLE),eq("currency","INR"),eq("provider","razorpay"))).first();
        check(o!=null,CONFLICT,"Refund does not match a settled order.");
        for(var old:o.getList("refunds",Document.class,List.of()))if(rid.equals(old.get("id"))){
            check(number(old,"amount_paise",0)==amount,CONFLICT);return;
        }
        long prior=number(o,"refunded_paise",0);
        check(amount<=number(o,"amount_paise",0)-prior,CONFLICT);
        var changes=new ArrayList<org.bson.conversions.Bson>();
        var refund=new Document("id",rid).append("amount_paise",amount);
        var pending=doc(o,"refund_request");
        if(rid.equals(pending.get("provider_id"))||pending.get("request_id")!=null&&pending.get("request_id").equals(e.get("receipt"))){
            check(amount==number(pending,"amount_paise",-1),CONFLICT);
            refund.putAll(pick(pending,"request_id by reason at"));
            changes.add(unset("refund_request"));
        }
        // Money of an order that never took effect. After its refund the captured payment must not be applied any more.
        if(!"paid".equals(o.get("status")))changes.add(set("status",prior+amount==number(o,"amount_paise",0)?"cancelled":"needs_reconciliation"));
        changes.add(inc("refunded_paise",amount));changes.add(push("refunds",refund));
        try{
            var update=b.orders.updateOne(and(eq("_id",o.get("_id")),eq("status",o.get("status")),eq("refunded_paise",o.get("refunded_paise")),
                    eq("refund_request",o.get("refund_request")),ne("refunds.id",rid)),combine(changes));
            if(update.getModifiedCount()==0)check(b.orders.find(and(eq("_id",o.get("_id")),elemMatch("refunds",and(eq("id",rid),
                    eq("amount_paise",amount))))).first()!=null,CONFLICT);
        }catch(com.mongodb.MongoWriteException ex){throw new ResponseStatusException(CONFLICT);}
        b.notify(o.getString("owner_id"),"refund-"+rid,"Refund processed","A refund of "+rupees(amount)+" has been processed.","success");
    }
}
