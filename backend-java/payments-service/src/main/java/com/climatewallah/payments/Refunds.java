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
final class Refunds extends Secured {
    private final Checkout checkout;
    Refunds(Billing b,Checkout checkout){super(b);this.checkout=checkout;}
    @PostMapping("/admin/portal/transactions/{id}/cancel")
    Document cancel(@RequestAttribute("actor") Actor a,@PathVariable String id,@RequestBody Document d){
        a.admin();check(!a.delegated(),FORBIDDEN);check(yes(d,"confirmed"),UNPROCESSABLE_ENTITY);
        String reason=str(d,"reason",1,500);
        var row=b.orders.findOneAndUpdate(and(eq("id",id),in("status","failed","created"),eq("transaction_id",null)),
                combine(set("status","cancelled"),set("cancel_reason",reason),set("cancelled_by",a.id()),set("updated_at",now()),unset("request_key")));
        check(row!=null,CONFLICT);b.log(a,"checkout_cancelled","payment_order",id,"Unpaid checkout cancelled",new Document());
        b.notify(row.getString("owner_id"),"cancel-"+id,"Checkout cancelled","Your unpaid checkout was cancelled. No payment was taken.","info");
        return new Document("status","cancelled").append("scope","local_checkout");
    }
    @PostMapping("/admin/portal/transactions/{id}/refund")
    Document refund(@RequestAttribute("actor") Actor a,@PathVariable String id,@RequestBody Document d){
        a.admin();check(!a.delegated(),FORBIDDEN);check(yes(d,"confirmed"),UNPROCESSABLE_ENTITY);
        var s=b.policy();check(yes(s,"paid_mode"),CONFLICT);
        var credentials=b.credentials(s);
        String reason=str(d,"reason",1,500),key=str(d,"request_id",10,36);
        check(key.matches("[A-Za-z0-9_-]+"),UNPROCESSABLE_ENTITY);
        long amount=integer(d,"amount_paise",1,Long.MAX_VALUE);
        var o=found(b.orders.find(and(eq("id",id),eq("status","paid"),eq("provider","razorpay"),ne("is_demo",true),eq("currency","INR"))).first());
        String payment=str(o,"transaction_id",1,100);
        check(payment.matches("pay_[a-zA-Z0-9]+")&&Objects.equals(o.get("key_id"),credentials.get("key_id")),CONFLICT);
        for(var done:o.getList("refunds",Document.class,List.of()))if(key.equals(done.get("request_id"))){
            check(amount==number(done,"amount_paise",-1),CONFLICT);
            return pick(done,"id amount_paise").append("status","processed");
        }
        var current=doc(o,"refund_request");
        if(!current.isEmpty()){
            check(key.equals(current.get("request_id"))&&amount==number(current,"amount_paise",-1)&&reason.equals(current.get("reason")),CONFLICT);
            if(current.get("provider_id")!=null)return pick(current,"provider_id status amount_paise");
        }else{
            check(amount<=number(o,"amount_paise",0)-number(o,"refunded_paise",0),CONFLICT);
            current=new Document("request_id",key).append("reason",reason).append("amount_paise",amount).append("status","requested")
                    .append("by",a.id()).append("at",now());
            check(b.orders.updateOne(and(eq("_id",o.get("_id")),eq("refund_request",null),eq("refunded_paise",o.get("refunded_paise"))),
                    set("refund_request",current)).getMatchedCount()==1,CONFLICT);
            b.log(a,"refund_requested","payment_order",id,"Refund requested",new Document());
        }
        var request=new Document("amount",amount).append("speed","normal").append("receipt",key);
        var reply=b.gateway.call(credentials,"payments/"+payment+"/refund",request,key);
        String rid=str(reply,"id",1,100);
        check(payment.equals(reply.get("payment_id"))&&number(reply,"amount",-1)==amount&&"INR".equals(reply.get("currency")),BAD_GATEWAY);
        b.orders.updateOne(and(eq("id",id),eq("refund_request.request_id",key)),combine(set("refund_request.provider_id",rid),set("refund_request.status","pending")));
        if("processed".equals(reply.get("status")))checkout.refund(reply);
        else if("failed".equals(reply.get("status")))checkout.refundFailed(reply);
        return pick(reply,"id status amount");
    }
}
