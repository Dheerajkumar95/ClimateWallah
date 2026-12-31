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
        var o=found(b.orders.find(and(eq("id",id),in("status",Checkout.REFUNDABLE),eq("provider","razorpay"),ne("is_demo",true),eq("currency","INR"))).first());
        String payment=str(o,"transaction_id",1,100);
        check(payment.matches("pay_[a-zA-Z0-9]+"),CONFLICT);
        if(!Objects.equals(o.get("key_id"),credentials.get("key_id")))prove(credentials,o,payment);
        for(var done:o.getList("refunds",Document.class,List.of()))if(key.equals(done.get("request_id"))){
            check(amount==number(done,"amount_paise",-1),CONFLICT);
            return pick(done,"id amount_paise").append("status","processed");
        }
        var current=doc(o,"refund_request");
        boolean fresh=current.isEmpty();
        if(!fresh){
            check(key.equals(current.get("request_id"))&&amount==number(current,"amount_paise",-1)&&reason.equals(current.get("reason")),CONFLICT);
            if(current.get("provider_id")!=null)return pick(current,"provider_id status amount_paise");
            // The first answer was lost. Look for the refund before asking again.
            if(checkout.syncRefund(credentials,o)){
                var after=found(b.orders.find(eq("id",id)).first());
                for(var done:after.getList("refunds",Document.class,List.of()))if(key.equals(done.get("request_id")))
                    return pick(done,"id amount_paise").append("status","processed");
                var open=doc(after,"refund_request");
                return open.isEmpty()?new Document("status","failed").append("amount_paise",amount):pick(open,"provider_id status amount_paise");
            }
        }else{
            check(amount<=number(o,"amount_paise",0)-number(o,"refunded_paise",0),CONFLICT);
            current=new Document("request_id",key).append("reason",reason).append("amount_paise",amount).append("status","requested")
                    .append("by",a.id()).append("at",now());
            check(b.orders.updateOne(and(eq("_id",o.get("_id")),eq("status",o.get("status")),eq("refund_request",null),eq("refunded_paise",o.get("refunded_paise"))),
                    combine(set("refund_request",current),unset("recovery"),set("status","paid".equals(o.get("status"))?"paid":"needs_reconciliation"))).getMatchedCount()==1,CONFLICT);
            b.log(a,"refund_requested","payment_order",id,"Refund requested",new Document());
        }
        var request=new Document("amount",amount).append("speed","normal").append("receipt",key);
        Document reply;
        try{reply=b.gateway.call(credentials,"payments/"+payment+"/refund",request,key);}
        catch(Gateway.Rejected refused){
            // Only a first attempt proves that no refund exists. A repeated one may follow a request that is still running.
            if(!fresh&&Instant.parse(current.getString("at")).isAfter(Instant.now().minus(Recovery.UNCERTAIN)))throw refused;
            b.orders.updateOne(and(eq("id",id),eq("refund_request.request_id",key),eq("refund_request.provider_id",null)),unset("refund_request"));
            b.log(a,"refund_refused","payment_order",id,"Refund refused by the payment provider",new Document("amount_paise",amount));
            throw new ResponseStatusException(BAD_GATEWAY,"The payment provider refused this refund. No money was returned.");
        }
        String rid=str(reply,"id",1,100);
        check(payment.equals(reply.get("payment_id"))&&number(reply,"amount",-1)==amount&&"INR".equals(reply.get("currency")),BAD_GATEWAY);
        b.orders.updateOne(and(eq("id",id),eq("refund_request.request_id",key)),combine(set("refund_request.provider_id",rid),set("refund_request.status","pending")));
        if("processed".equals(reply.get("status")))checkout.refund(reply);
        else if("failed".equals(reply.get("status")))checkout.refundFailed(reply);
        return pick(reply,"id status amount");
    }
    /** Orders of the previous application have no key, and a key can be replaced. The provider account itself then confirms the payment. */
    private void prove(Document credentials,Document order,String payment){
        Document entity;
        try{entity=b.gateway.call(credentials,"payments/"+payment,null,null);}
        catch(Gateway.Rejected unknown){throw new ResponseStatusException(CONFLICT,"This payment belongs to another payment account.");}
        check(payment.equals(entity.get("id"))&&"INR".equals(entity.get("currency"))&&Checkout.providerOrder(order).equals(entity.get("order_id"))
                &&number(entity,"amount",-1)==number(order,"amount_paise",0),CONFLICT,"This payment does not match the order.");
    }
}
