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
final class Finance extends Secured {
    Finance(Billing b){super(b);}
    static void people(Billing b,List<Document> rows,String key,String target){
        var ids=rows.stream().map(x->x.getString(key)).distinct().toList();
        var owners=new HashMap<String,Document>();
        for(var u:b.users.find(in("id",ids)).projection(projection("id name email role public_id")))owners.put(u.getString("id"),u);
        for(var row:rows)row.put(target,owners.getOrDefault(row.getString(key),new Document()));
    }
    @GetMapping("/admin/portal/transactions")
    List<Document> transactions(@RequestAttribute("actor") Actor a){
        a.admin();
        var list=b.orders.find().projection(projection("id kind quote owner_id project_id amount_paise currency created_at updated_at provider_order_id razorpay_order_id provider status transaction_id payment_id razorpay_payment_id invoice_number paid_at refunded_paise refunds refund_request"))
                .sort(new Document("created_at",-1)).limit(3000).into(new ArrayList<>());
        people(b,list,"owner_id","owner");return list;
    }
    @GetMapping("/admin/portal/audit-logs")
    List<Document> logs(@RequestAttribute("actor") Actor a,@RequestParam(defaultValue="300")int limit){
        a.admin();return b.db.getCollection("audit_logs").find().projection(new Document("_id",0)).sort(new Document("created_at",-1))
                .limit(Math.clamp(limit,1,1000)).into(new ArrayList<>());
    }
    @GetMapping("/admin/portal/billing-report/balances")
    List<Document> balances(@RequestAttribute("actor") Actor a){
        a.admin();
        return b.earnings.aggregate(List.of(Document.parse("{$match:{payment_mode:{$ne:'test'},is_demo:{$ne:true}}}"),
                Document.parse("{$group:{_id:{kind:'$kind',status:'$status'},amount:{$sum:{$ifNull:['$gross_paise','$base_paise']}}}}")))
                .into(new ArrayList<>());
    }
    private static Instant date(String value,int offset){
        try{return LocalDate.parse(value).plusDays(offset).atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant();}
        catch(DateTimeException ex){throw new ResponseStatusException(UNPROCESSABLE_ENTITY);}
    }
    private List<org.bson.conversions.Bson> query(Map<String,String> f){
        var stages=new ArrayList<org.bson.conversions.Bson>();
        var match=Document.parse("{is_demo:{$ne:true},payment_mode:{$ne:'test'},currency:{$in:['INR',null]}}");
        var dates=new Document();
        if(f.containsKey("start"))dates.put("$gte",date(f.get("start"),0).toString());
        if(f.containsKey("end"))dates.put("$lt",date(f.get("end"),1).toString());
        if(dates.size()==2)check(dates.getString("$gte").compareTo(dates.getString("$lt"))<0,UNPROCESSABLE_ENTITY);
        if(!dates.isEmpty())match.append("created_at",dates);
        stages.add(Aggregates.match(match));
        stages.add(Aggregates.sort(new Document("created_at",-1).append("id",-1)));
        var fields=projection("id owner_id project_id created_at amount_paise status invoice_number provider provider_order_id");
        fields.append("reference",new Document("$ifNull",List.of("$transaction_id","$provider_order_id","$id")))
                .append("refunded_paise",new Document("$ifNull",List.of("$refunded_paise",0))).append("plan","$quote.service")
                .append("role",Document.parse("{$switch:{branches:[{case:{$eq:['$kind','client_review_fee']},then:'client'},{case:{$eq:['$kind','reviewer_monthly_plan']},then:'reviewer'},{case:{$eq:['$kind','auditor_monthly_plan']},then:'auditor'}],default:'other'}}"))
                .append("state",Document.parse("{$switch:{branches:[{case:{$eq:['$status','paid']},then:'successful'},{case:{$in:['$status',['failed','create_failed','cancelled','expired']]},then:'failed'},{case:{$in:['$status',['apply_failed','needs_reconciliation']]},then:'attention'}],default:'pending'}}"))
                .append("product","$quote.product");
        stages.add(Aggregates.project(fields));
        stages.add(Document.parse("{$set:{service:{$cond:[{$eq:['$role','client']},{$cond:[{$eq:['$product','energy']},'energy','certification']},'$role']}}}"));
        stages.add(Aggregates.unset("product"));
        for(var entry:Map.of("role","client reviewer auditor","service","certification energy reviewer auditor other","state","successful failed refunded attention pending").entrySet()){
            String k=entry.getKey(),v=f.getOrDefault(k,"");
            if(v.isEmpty())continue;
            check(List.of(entry.getValue().split(" ")).contains(v),UNPROCESSABLE_ENTITY);
            stages.add(Aggregates.match(v.equals("refunded")?gt("refunded_paise",0):eq(k,v)));
        }
        String search=f.getOrDefault("q","").strip();check(search.length()<=100,UNPROCESSABLE_ENTITY);
        if(!search.isEmpty()){
            var pattern=java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(search),java.util.regex.Pattern.CASE_INSENSITIVE);
            var ids=b.users.find(or(regex("name",pattern),regex("public_id",pattern))).projection(projection("id")).limit(5001)
                    .map(u->u.getString("id")).into(new ArrayList<>());
            check(ids.size()<=5000,UNPROCESSABLE_ENTITY);
            stages.add(Aggregates.match(or(in("owner_id",ids),regex("id",pattern),regex("owner_id",pattern),regex("project_id",pattern),
                    regex("reference",pattern),regex("invoice_number",pattern),regex("provider_order_id",pattern))));
        }
        return stages;
    }
    private void fill(List<Document> rows){
        people(b,rows,"owner_id","owner");
        for(var row:rows){row.putAll(pick(doc(row,"owner"),"name public_id"));row.remove("owner");}
    }
    @GetMapping("/admin/portal/billing-report")
    Document report(@RequestAttribute("actor") Actor a,@RequestParam Map<String,String> filters,@RequestParam(defaultValue="1")int page){
        a.admin();check(page>=1&&page<=1000000,UNPROCESSABLE_ENTITY);
        var stages=query(filters);
        stages.add(Aggregates.facet(new Facet("rows",Aggregates.skip((page-1)*10),Aggregates.limit(10)),
                new Facet("groups",Document.parse("{$group:{_id:{service:'$service',state:'$state'},count:{$sum:1},gross:{$sum:{$cond:[{$or:[{$eq:['$state','successful']},{$gt:['$refunded_paise',0]}]},'$amount_paise',0]}},refund:{$sum:'$refunded_paise'}}}"))));
        var result=found(b.orders.aggregate(stages).allowDiskUse(true).first());
        fill(result.getList("rows",Document.class));
        long count=result.getList("groups",Document.class).stream().mapToLong(g->number(g,"count",0)).sum();
        return result.append("total",count).append("page_size",10).append("can_export",a.manages(""));
    }
    static String csv(Object input){
        String v=Objects.toString(input,"");
        if(v.stripLeading().matches("(?s)^[=+@-].*")||v.matches("(?s)^[\\t\\r\\n].*"))v="'"+v;
        return v.matches("(?s).*[\",\r\n].*")?"\""+v.replace("\"","\"\"")+"\"":v;
    }
    private void write(PrintWriter w,List<Document> batch){
        fill(batch);
        for(var row:batch){
            var cells=new ArrayList<String>();
            for(String k:"created_at id reference invoice_number name public_id role service plan provider status".split(" "))cells.add(csv(row.get(k)));
            long amount=number(row,"amount_paise",0),refund=number(row,"refunded_paise",0),
                    // A refund of an order that never took effect: the money was collected and returned.
                    gross="successful".equals(row.get("state"))||refund>0?amount:0;
            for(long v:new long[]{amount,gross,refund,gross-refund})cells.add(BigDecimal.valueOf(v,2).toPlainString());
            w.print(String.join(",",cells)+"\r\n");
        }
        batch.clear();
    }
    @GetMapping("/admin/portal/billing-report/export")
    void export(@RequestAttribute("actor") Actor a,@RequestParam Map<String,String> filters,HttpServletResponse res)throws IOException{
        a.admin();check(a.manages(""),FORBIDDEN,"Billing access required.");var stages=query(filters);
        b.log(a,"billing_export","billing","transactions","CSV transaction report requested",new Document());res.setContentType("text/csv;charset=UTF-8");
        res.setHeader("Content-Disposition","attachment; filename=climatewallah-transactions.csv");
        var w=res.getWriter();w.print("\ufeffCreated (UTC),Order ID,Reference,Invoice,Customer,Account,Role,Service,Plan,Provider,Status,Order INR,Collected INR,Refunded INR,Net INR\r\n");
        var batch=new ArrayList<Document>();
        try(var cur=b.orders.aggregate(stages).allowDiskUse(true).batchSize(250).iterator()){
            while(cur.hasNext()){batch.add(cur.next());if(batch.size()==250)write(w,batch);}
            if(!batch.isEmpty())write(w,batch);
        }
    }
}
