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
final class PaymentEvents {
    private final Billing b;private final Checkout checkout;
    PaymentEvents(Billing b,Checkout checkout){this.b=b;this.checkout=checkout;}
    @GetMapping("/payments/methods")
    Document methods(HttpServletResponse res){res.setHeader("Cache-Control","no-store");return Prices.methods(b.policy());}
    static Document event(HttpServletRequest req,String secret)throws IOException{
        byte[] body=req.getInputStream().readNBytes(262145);
        check(body.length<=262144,BAD_REQUEST);
        Gateway.verify(secret,body,req.getHeader("X-Razorpay-Signature"));
        try{return Document.parse(new String(body,java.nio.charset.StandardCharsets.UTF_8));}
        catch(RuntimeException ex){throw new ResponseStatusException(BAD_REQUEST);}
    }
    @PostMapping("/webhooks/razorpay")
    Document webhook(HttpServletRequest req)throws IOException{
        var data=event(req,b.credentials(b.policy()).getString("payment_webhook_secret"));
        String kind=str(data,"event",1,100);var payload=doc(data,"payload");
        if(kind.equals("refund.failed"))checkout.refundFailed(doc(doc(payload,"refund"),"entity"));
        if(kind.equals("refund.processed"))checkout.refund(doc(doc(payload,"refund"),"entity"));
        if(Set.of("payment.failed","payment.captured","order.paid").contains(kind)){
            var entity=doc(doc(payload,"payment"),"entity");
            // The same provider account can also collect payments that do not belong to this application.
            var row=!(entity.get("order_id") instanceof String id)?null:b.orders.find(and(eq("provider_order_id",id),eq("provider","razorpay"))).first();
            if(row!=null){
                if(kind.equals("payment.failed"))b.orders.updateOne(and(eq("_id",row.get("_id")),eq("status","created")),
                        combine(set("status","failed"),set("updated_at",now())));
                else try{checkout.capture(row,entity);}
                catch(ResponseStatusException failure){
                    // The capture is recorded and Recovery repeats it. Endless refusals would make the provider switch the webhook off.
                    if(b.orders.countDocuments(and(eq("_id",row.get("_id")),eq("status","apply_failed"),eq("transaction_id",entity.get("id"))))==0)throw failure;
                }
            }
        }
        return new Document("received",true);
    }
    @PostMapping("/webhooks/razorpayx")
    Document payouts(HttpServletRequest req)throws IOException{
        var data=event(req,b.payoutSecret);
        var entity=doc(doc(doc(data,"payload"),"payout"),"entity");
        // Transfers made in the provider's own dashboard have no reference of this application.
        if(entity.get("reference_id") instanceof String)Payouts.settle(b,entity);
        return new Document("received",true);
    }
}
