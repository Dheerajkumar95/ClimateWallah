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
            String id=str(entity,"order_id",1,100);
            var row=b.orders.find(and(eq("provider_order_id",id),eq("provider","razorpay"))).first();
            if(row!=null){
                if(kind.equals("payment.failed"))b.orders.updateOne(and(eq("_id",row.get("_id")),eq("status","created")),
                        combine(set("status","failed"),set("updated_at",now())));
                else checkout.capture(row,entity);
            }
        }
        return new Document("received",true);
    }
    @PostMapping("/webhooks/razorpayx")
    Document payouts(HttpServletRequest req)throws IOException{
        var data=event(req,b.payoutSecret);
        Payouts.settle(b,doc(doc(doc(data,"payload"),"payout"),"entity"));
        return new Document("received",true);
    }
}
