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
final class Prices extends Secured {
    Prices(Billing b){super(b);}
    static BigDecimal decimal(Document d,String k,int fallback){
        try{
            var n=new BigDecimal(d.getOrDefault(k,fallback).toString());
            check(n.signum()>=0&&n.compareTo(BigDecimal.valueOf(100))<=0&&Math.abs((long)n.scale())<=8,BAD_REQUEST);
            return n;
        }catch(NumberFormatException|NullPointerException e){throw new ResponseStatusException(BAD_REQUEST);}
    }
    static List<Document> tiers(Document policy){
        var list=new ArrayList<Document>();
        var ids=new HashSet<String>();long previous=0;
        check(policy.getOrDefault("area_tiers",List.of()) instanceof List<?> l&&l.size()<=200,BAD_REQUEST);
        for(Object item:(List<?>)policy.getOrDefault("area_tiers",List.of())){
            check(item instanceof Map<?,?>,BAD_REQUEST);
            var t=new Document();((Map<?,?>)item).forEach((k,v)->t.put(k.toString(),v));
            String id=str(t,"id",1,100),label=str(t,"label",1,200);
            check(ids.add(id),BAD_REQUEST);
            previous=integer(t,"max_sqft",previous+1,10000000000L);
            long base=integer(t,"base_paise",100,100000000);
            long expert=t.containsKey("expert_paise")?integer(t,"expert_paise",100,100000000):base;
            list.add(new Document("id",id).append("label",label).append("max_sqft",previous).append("base_paise",base).append("expert_paise",expert));
        }
        return list;
    }
    static Document money(Map<String,Object> quote){
        var out=new Document(quote);
        if(out.get("gst_rate") instanceof BigDecimal n)out.put("gst_rate",n.doubleValue());
        return out;
    }
    static Document service(Billing b,Document settings,Document p,boolean energy,boolean expert){
        var info=doc(p,"building_info");var payment=doc(p,"review_payment");
        String code=p.get("certification_type","IGBC");
        var type=energy?null:b.cert.getCollection("certification_types").find(eq("code",code)).first();
        var rates=tiers(settings).stream().map(t->new Quotes.Tier(t.getString("id"),t.getString("label"),
                t.getLong("max_sqft"),t.getLong("base_paise"),t.getLong("expert_paise"))).toList();
        return money(new Quotes().service(new Quotes.Quote(energy,expert,yes(settings,"paid_mode"),yes(p,"complimentary_submission"),
                yes(doc(p,"expert_request"),"complimentary"),payment.getString("status"),doc(payment,"quote").getString("service"),
                Objects.toString(info.get("target_area"),""),info.getString("target_unit"),Objects.toString(info.get("built_up_area"),""),
                info.getString("built_up_unit"),rates,code,type==null?BigDecimal.ONE:decimal(type,"price_multiplier",1),
                decimal(settings,"gst_rate",18),number(settings,"energy_standard_paise",0),number(settings,"energy_expert_paise",0))));
    }
    static Document plan(Document policy,Document user){
        String role=user.getString("role");
        long base=number(policy,"reviewer_monthly_plan_paise",29900);
        int days=(int)number(policy,"reviewer_plan_days",30);
        if(!yes(policy,"paid_mode")||yes(user,"is_demo")||role.equals("reviewer")&&!yes(user,"requires_subscription")
                ||number(policy,role+"_monthly_plan_paise",base)==0)
            return new Document("complimentary",true).append("total_paise",0).append("currency","INR");
        return money(new Quotes().professional(new Quotes.Plan(role,base,number(policy,"auditor_monthly_plan_paise",base),
                days,(int)number(policy,"auditor_plan_days",days),(int)number(policy,"reviewer_monthly_limit",0),
                (int)number(policy,"auditor_monthly_limit",0),decimal(policy,"gst_rate",18))));
    }
    static Document subscription(Document u,boolean free){
        if(free)return new Document("active",true).append("grandfathered",true).append("status","active").append("days_remaining",null).append("ends_at",null);
        var sub=pick(doc(u,"subscription"),"starts_at ends_at updated_at order_id payment_id transaction_id provider extended_at mode status");
        if(sub.get("ends_at")==null)return sub.append("active",false).append("status","not_started").append("ends_at",null).append("days_remaining",null);
        long seconds=0;
        try{seconds=Duration.between(Instant.now(),Instant.parse(sub.get("ends_at",""))).getSeconds();}catch(DateTimeException ignored){}
        boolean active=seconds>0&&"active".equals(sub.get("status"));
        return sub.append("active",active).append("status",active?"active":"expired")
                .append("days_remaining",Math.max(0,(seconds+86399)/86400));
    }
    @GetMapping("/reviewer/plan-quote")
    Document planQuote(@RequestAttribute("actor") Actor a){a.only("auditor","reviewer");return plan(b.policy(),b.person(a));}
    @GetMapping("/client/projects/{project_id}/review-quote")
    Document quote(@PathVariable String project_id,@RequestAttribute("actor") Actor a){
        a.only("client");var p=found(b.projects(false).find(and(eq("client_id",a.id()),eq("id",project_id))).first());
        check(Set.of("draft","changes_requested").contains(p.get("status")),CONFLICT);
        return service(b,b.policy(),p,false,false);
    }
    @GetMapping("/professional/plan")
    Document professional(@RequestAttribute("actor") Actor a){
        a.only("reviewer","auditor");
        var user=b.person(a);var policy=b.policy();var quote=plan(policy,user);
        boolean free=yes(quote,"complimentary"),paid=yes(policy,"paid_mode"),approved="approved".equals(user.get(a.role()+"_status"));
        String period=YearMonth.now(ZoneOffset.UTC).toString();
        var usage=b.db.getCollection("plan_usage").find(eq("_id",a.id()+"-"+period)).first();
        int used=usage==null?0:usage.getList("projects",String.class,List.of()).size();
        long limit=paid&&!a.demo()?number(policy,a.role()+"_monthly_limit",0):0;
        var sub=subscription(user,free);
        return pick(sub,"active ends_at days_remaining").append("approved",approved).append("paid",paid).append("complimentary",free)
                .append("quote",free?null:quote).append("period",period).append("used",used).append("limit",limit)
                .append("can_receive",approved&&yes(sub,"active")&&(limit==0||used<limit))
                .append("earnings",b.earnings.find(eq("reviewer_id",a.id())).projection(projection("project_name base_paise status")).limit(500).into(new ArrayList<>()));
    }
    @GetMapping("/admin/portal/billing-settings")
    Document billing(@RequestAttribute("actor") Actor a){
        a.only("admin");var s=b.policy();s.remove("_id");s.remove("gateway");
        s.putIfAbsent("refund_policy","Refund requests are reviewed by the administrator. A request is pending until the payment provider confirms it. Approved refunds go back through the original payment method.");
        return s.append("can_price",!a.demo()&&!a.delegated()).append("can_payout",!a.demo()&&a.manages("payouts"));
    }
    @PutMapping("/admin/portal/billing-settings")
    Document prices(@RequestAttribute("actor") Actor a,@RequestBody Document data){
        a.admin();check(!data.containsKey("paid_mode")&&!data.containsKey("gateway"),BAD_REQUEST);
        check(!a.delegated(),FORBIDDEN,"Only the Super Admin can set prices and plans.");
        var s=b.policy();var patch=new Document();
        for(String field:"energy_standard_paise energy_expert_paise reviewer_monthly_plan_paise auditor_monthly_plan_paise reviewer_monthly_limit auditor_monthly_limit reviewer_plan_days auditor_plan_days reviewer_project_earning_paise auditor_project_earning_paise".split(" ")){
            if(!data.containsKey(field))continue;
            boolean days=field.endsWith("_days");
            long n=integer(data,field,days?1:0,days?366:100000000);
            if(field.endsWith("_paise")&&!field.contains("earning"))check(n==0||n>=100,BAD_REQUEST);
            patch.put(field,n);
        }
        if(data.containsKey("gst_rate"))patch.put("gst_rate",decimal(data,"gst_rate",18).doubleValue());
        if(data.containsKey("area_tiers")){var list=tiers(data);check(!list.isEmpty(),BAD_REQUEST);patch.put("area_tiers",list);}
        if(data.containsKey("refund_policy"))patch.put("refund_policy",str(data,"refund_policy",1,4000));
        check(!patch.isEmpty(),BAD_REQUEST);
        for(String k:List.of("monthly_plan_paise","plan_days"))
            if(patch.containsKey("reviewer_"+k)&&!s.containsKey("auditor_"+k))
                patch.putIfAbsent("auditor_"+k,number(s,"reviewer_"+k,k.equals("plan_days")?30:29900));
        long version=number(s,"price_revision",0);
        if(data.containsKey("price_revision"))check(integer(data,"price_revision",0,Long.MAX_VALUE)==version,CONFLICT);
        patch.append("price_revision",version+1).append("updated_at",now());
        check(b.settings.updateOne(and(eq("_id",s.get("_id")),eq("price_revision",s.get("price_revision"))),new Document("$set",patch)).getMatchedCount()==1,CONFLICT);
        b.log(a,"billing_settings_updated","billing_settings","billing","Billing and pricing settings updated",patch);return billing(a);
    }
    static Document methods(Document s){
        boolean live=yes(s,"paid_mode");
        return new Document("mode",live?"live":"test").append("razorpay_enabled",live&&yes(doc(s,"gateway"),"razorpay_enabled"));
    }
    private static String mask(String value,int start){
        String s=value==null?"":value.strip();
        return s.length()<=start+4?"•".repeat(s.length()):s.substring(0,start)+"•".repeat(Math.max(8,s.length()-start-4))+s.substring(s.length()-4);
    }
    @GetMapping("/admin/portal/payment-settings")
    Document settings(@RequestAttribute("actor") Actor a){
        a.only("admin");var s=b.policy();var g=doc(s,"gateway");var c=b.credentials(s);
        return methods(s).append("revision",number(g,"revision",0)).append("can_manage",!a.demo()&&a.manages("gateway"))
                .append("razorpay_configured",c.containsKey("key_id")&&c.containsKey("key_secret"))
                .append("key_id_masked",mask(c.getString("key_id"),6)).append("key_secret_masked",mask(c.getString("key_secret"),0))
                .append("webhook_secret_masked",mask(c.getString("payment_webhook_secret"),0));
    }
    @PutMapping("/admin/portal/payment-settings")
    Document configure(@RequestAttribute("actor") Actor a,@RequestBody Document data){
        a.admin();var s=b.policy();var g=doc(s,"gateway");var c=b.credentials(s);
        check(Set.of("mode","revision","confirm_live","key_id","key_secret","payment_webhook_secret").containsAll(data.keySet()),UNPROCESSABLE_ENTITY);
        long rev=integer(data,"revision",0,Integer.MAX_VALUE);
        check(rev==number(g,"revision",0),CONFLICT);
        String mode=str(data,"mode",1,8);check(Set.of("live","test").contains(mode),BAD_REQUEST);
        boolean live=mode.equals("live");
        for(String k:List.of("key_id","key_secret","payment_webhook_secret")){
            String value=str(data,k,0,256);if(!value.isBlank())c.put(k,value);
        }
        check(c.get("key_id","rzp_test_").startsWith("rzp_test_"),BAD_REQUEST);
        if(live){
            check(yes(data,"confirm_live")&&c.size()==3,BAD_REQUEST);
            b.gateway.call(c,"orders?count=1",null,null);
        }
        if(!c.equals(b.credentials(s)))check(b.orders.countDocuments(or(in("status","creating","created","failed","applying","apply_failed","needs_reconciliation"),
                exists("refund_request")))==0,CONFLICT);
        var next=new Document("revision",rev+1).append("razorpay_enabled",live).append("updated_at",now());
        if(!c.isEmpty())next.append("credentials_encrypted",b.seal("gateway",c));
        check(b.settings.updateOne(and(eq("_id",s.get("_id")),eq("gateway",s.get("gateway"))),
                combine(set("gateway",next),set("paid_mode",live))).getMatchedCount()==1,CONFLICT);
        b.log(a,"payment_settings_updated","payment_settings","billing","Payment settings updated",new Document("mode",mode).append("revision",rev+1));return settings(a);
    }
    @PostMapping("/admin/portal/payment-settings/test-razorpay")
    Document test(@RequestAttribute("actor") Actor a){
        a.admin();var c=b.credentials(b.policy());
        check(c.containsKey("key_id")&&c.containsKey("key_secret"),BAD_REQUEST,"Razorpay credentials are not configured.");
        b.gateway.call(c,"orders?count=1",null,null);return new Document("connected",true);
    }
}
