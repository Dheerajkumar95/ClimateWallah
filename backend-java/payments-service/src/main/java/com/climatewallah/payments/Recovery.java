package com.climatewallah.payments;

import java.time.*;
import java.util.*;
import com.climatewallah.platform.web.*;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static com.climatewallah.payments.Billing.*;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/**
 * Finishes what a crash, a timeout or a lost event left open. It only reads from the provider and then uses the same
 * transitions as the signed events. It never starts a payment, refund or transfer.
 */
@Component
@Profile("payments-preview")
final class Recovery implements AutoCloseable {
    /** Longer than all provider calls of one request together. Before that a request can still be running. */
    static final Duration UNCERTAIN=Duration.ofMinutes(10);
    /** Checks after 10, 20, 40 minutes and so on up to once a day, for about two weeks. */
    private static final int CHECKS=20;
    private final Billing b;
    private final Checkout checkout;
    private final String account;
    private final Periodic timer;

    Recovery(Billing b,Checkout checkout,@Value("${CW_PAY_PREVIEW_X_ACCOUNT:}") String account,
             @Value("${cw.recovery.first:${cw.reminders.first:PT2M}}") Duration first) {
        this.b=b;
        this.checkout=checkout;
        this.account=account;
        for (var rows:List.of(b.orders,b.payouts)) rows.createIndex(new Document("status",1).append("updated_at",1));
        b.orders.createIndex(new Document("refund_request.at",1),new com.mongodb.client.model.IndexOptions().sparse(true));
        // These records stay open until a person looks at them.
        OpenWork.gauge("cw.payments.open","records","orders",b.orders,() -> or(in("status","needs_reconciliation","apply_failed"),gte("recovery.checks",CHECKS)));
        OpenWork.gauge("cw.payments.open","records","payouts",b.payouts,() -> or(eq("status","needs_reconciliation"),gte("recovery.checks",CHECKS)));
        timer=new Periodic("Payment recovery",first,UNCERTAIN,()->run(Instant.now()));
    }

    static List<Document> items(Document reply) { return reply.getList("items",Document.class,List.of()); }

    void run(Instant now) {
        String before=now.minus(UNCERTAIN).toString();
        local(before);
        var policy=b.settings.find(eq("id","billing")).first();
        var credentials=policy==null?new Document():b.credentials(policy);
        if (credentials.get("key_id")==null || credentials.get("key_secret")==null) return;
        each(b.orders,and(eq("provider","razorpay"),eq("key_id",credentials.get("key_id")),lt("updated_at",before),
                or(in("status","created","failed","applying","apply_failed"),and(eq("status","cancelled"),eq("transaction_id",null)))),now,order -> {
            for (var payment:items(b.gateway.call(credentials,"orders/"+order.getString("provider_order_id")+"/payments",null,null)))
                if ("captured".equals(payment.get("status"))) { checkout.capture(order,payment); return; }
        });
        each(b.orders,and(eq("provider","razorpay"),in("status",Checkout.REFUNDABLE),lt("refund_request.at",before)),now,
                order -> checkout.syncRefund(credentials,order));
        each(b.payouts,and(eq("provider","razorpayx"),lt("updated_at",before),
                in("status","needs_reconciliation","queued","pending","processing","scheduled")),now,payout -> {
            if (payout.get("razorpay_payout_id") instanceof String id) {
                Payouts.settle(b,b.gateway.call(credentials,"payouts/"+id,null,null));
                return;
            }
            if (!account.matches("[A-Za-z0-9]+")) return;
            var found=items(b.gateway.call(credentials,"payouts?account_number="+account+"&reference_id="+payout.getString("id"),null,null));
            if (found.size()==1) Payouts.settle(b,found.getFirst());
        });
    }

    /** States that need no answer from the provider. */
    private void local(String before) {
        // The customer never received this order, so nobody can pay it.
        b.orders.updateMany(and(eq("status","creating"),lt("updated_at",before)),combine(set("status","create_failed"),unset("request_key")));
        for (var payout:b.payouts.find(and(eq("status","reserving"),lt("updated_at",before))).limit(100))
            b.payouts.updateOne(and(eq("_id",payout.get("_id")),eq("status","reserving")),combine(set("status","failed"),set("updated_at",now())));
        b.payouts.updateMany(and(eq("status","creating"),lt("updated_at",before)),set("status","needs_reconciliation"));
        // The batch reached its final state, but the earnings did not follow.
        var open=b.earnings.distinct("payout_id",and(eq("status","processing"),type("payout_id","string"),lt("payout_reserved_at",before)),String.class)
                .into(new ArrayList<>());
        for (var payout:b.payouts.find(in("id",open))) {
            if ("processed".equals(payout.get("status"))) Payouts.paid(b,payout);
            else if (Payouts.FAILED.contains(payout.get("status"))) Payouts.release(b,payout.getString("id"));
        }
    }

    private interface Step { void run(Document row); }

    /** Several instances may run. The first one that moves the next check forward takes the record. */
    private void each(MongoCollection<Document> rows,Bson open,Instant now,Step step) {
        var due=and(open,or(eq("recovery",null),and(lte("recovery.next",now.toString()),lt("recovery.checks",CHECKS))));
        for (var row:rows.find(due).sort(new Document("updated_at",1)).limit(50).into(new ArrayList<>())) {
            int checks=(int)number(doc(row,"recovery"),"checks",0);
            var next=now.plus(Duration.ofMinutes(Math.min(1440,10L<<Math.min(checks,8))));
            var claim=new Document("checks",checks+1).append("next",next.toString());
            if (rows.updateOne(and(eq("_id",row.get("_id")),eq("recovery",row.get("recovery"))),set("recovery",claim)).getModifiedCount()==0) continue;
            try { step.run(row); }
            catch (ResponseStatusException failure) {
                LoggerFactory.getLogger(Recovery.class).warn("Recovery of {} stays open ({})",row.get("id"),failure.getStatusCode().value());
            }
        }
    }

    @Override public void close() { timer.close(); }
}
