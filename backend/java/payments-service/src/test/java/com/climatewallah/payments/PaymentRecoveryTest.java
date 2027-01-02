package com.climatewallah.payments;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.payments.Billing.*;
import static com.climatewallah.payments.FakeRazorpay.Fault.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class PaymentRecoveryTest extends ProviderCase {
    static final String REFUND="POST payments/id/refund",PAYOUT="POST payouts";
    @DynamicPropertySource static void props(DynamicPropertyRegistry p) {
        common(p,"cw_pay_preview_r"+uid().substring(0,8));
        p.add("cw.pay.fixture-port",server::port);
        p.add("CW_PAY_PREVIEW_X_ACCOUNT",()->"2323230000000000");
    }
    @BeforeEach void live() throws Exception { keys("rzp_test_fixture_001","secret"); }

    static String sign(String secret,String body) throws Exception {
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(Gateway.bytes(secret),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(Gateway.bytes(body)));
    }
    void event(String path,String kind,String type,Document entity,int code) throws Exception {
        var payload=new Document("event",kind).append("payload",type==null?new Document():new Document(type,new Document("entity",entity)));
        String raw=payload.toJson();
        var reply=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/webhooks/"+path))
                .header("X-Razorpay-Signature",sign(path.equals("razorpay")?"hook":"xfixture",raw)).POST(HttpRequest.BodyPublishers.ofString(raw)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(code,reply.statusCode(),reply.body());
    }
    Document paidOrder() throws Exception {
        var payment=server.pay(checkout().getString("order_id"),"captured");
        recover();
        assertEquals("paid",order().get("status"));
        return payment;
    }

    @Test void lostCallbackIsAppliedOnceAndRefunded() throws Exception {
        var open=checkout();
        server.pay(open.getString("order_id"),"failed");
        recover();
        assertEquals("created",order().get("status"),"a failed attempt does not close the order");
        var payment=server.pay(open.getString("order_id"),"captured");
        recover();
        recover();
        event("razorpay","payment.captured","payment",payment,200);
        assertEquals("paid",order().get("status"));
        assertEquals(payment.get("id"),doc(b.projects(true).find().first(),"review_payment").get("payment_id"));
        assertEquals(1,b.views.getCollection("notifications").countDocuments(new Document("title","Payment receipt ready")));
        server.refundState="processed";
        refundJourney();
        assertEquals(1,server.refunds.size());
    }
    @Test void captureThatCannotTakeEffectIsKeptAndCanBeReturned() throws Exception {
        var payment=server.pay(checkout().getString("order_id"),"captured");
        b.projects(true).updateOne(new Document("id","audit"),new Document("$set",new Document("status","deleted")));
        event("razorpay","payment.captured","payment",payment,200);
        assertEquals("apply_failed",order().get("status"));
        server.refundState="processed";
        call("POST",refundPath(),"admin",refundInput("part-refund-1",180),200);
        assertEquals("needs_reconciliation",order().get("status"));
        call("POST",refundPath(),"admin",refundInput("rest-refund-1",1000),200);
        assertEquals("cancelled",order().get("status"));
        b.projects(true).updateOne(new Document("id","audit"),new Document("$set",new Document("status","draft")));
        event("razorpay","payment.captured","payment",payment,200);
        recover();
        assertEquals("cancelled",order().get("status"),"returned money never buys a service");
        assertFalse(b.projects(true).find().first().containsKey("review_payment"));
        var groups=call("GET","admin/portal/billing-report","admin",null,200).getList("groups",Document.class);
        assertEquals(List.of(1180L,1180L),List.of(number(groups.getFirst(),"gross",0),number(groups.getFirst(),"refund",0)));
    }
    @Test void projectThatIsBackReceivesTheCapturedPayment() throws Exception {
        var payment=server.pay(checkout().getString("order_id"),"captured");
        b.projects(true).updateOne(new Document("id","audit"),new Document("$set",new Document("status","deleted")));
        recover();
        assertEquals("apply_failed",order().get("status"));
        b.projects(true).updateOne(new Document("id","audit"),new Document("$set",new Document("status","draft")));
        recover();
        assertEquals("paid",order().get("status"));
        assertEquals(payment.get("id"),order().get("transaction_id"));
    }
    @Test void closedCheckoutNeverConfirmsAPayment() throws Exception {
        var open=checkout();
        call("POST","admin/portal/transactions/"+order().get("id")+"/cancel","admin",new Document("confirmed",true).append("reason","Client request"),200);
        var payment=server.pay(open.getString("order_id"),"captured");
        String oid=open.getString("order_id"),pid=payment.getString("id");
        var proof=new Document("razorpay_order_id",oid).append("razorpay_payment_id",pid).append("razorpay_signature",sign("secret",oid+"|"+pid));
        assertTrue(send("POST","payments/verify","client",proof).body().contains("Do not pay again"));
        assertEquals("needs_reconciliation",order().get("status"));
    }
    @Test void lateCaptureOfAClosedCheckoutIsFoundWithoutAnEvent() throws Exception {
        var open=checkout();
        call("POST","admin/portal/transactions/"+order().get("id")+"/cancel","admin",new Document("confirmed",true).append("reason","Client request"),200);
        server.pay(open.getString("order_id"),"captured");
        recover();
        assertEquals("needs_reconciliation",order().get("status"));
    }
    @Test void refusedRefundReleasesTheOrderAndALostAnswerDoesNot() throws Exception {
        paidOrder();
        server.faults.put(REFUND,REFUSED);
        call("POST",refundPath(),"admin",refundInput("refund-request-1",500),502);
        assertFalse(order().containsKey("refund_request"));
        server.faults.put(REFUND,LOST);
        call("POST",refundPath(),"admin",refundInput("refund-request-2",500),502);
        assertEquals("requested",doc(order(),"refund_request").get("status"));
        call("POST",refundPath(),"admin",refundInput("refund-request-3",100),409);
        assertEquals("pending",call("POST",refundPath(),"admin",refundInput("refund-request-2",500),200).get("status"));
        assertEquals(1,server.refunds.size());
        server.refunds.values().forEach(r -> r.put("status","processed"));
        recover();
        assertEquals(500,number(order(),"refunded_paise",0));
        assertEquals("refund-request-2",order().getList("refunds",Document.class).getFirst().get("request_id"));
        assertEquals(2,server.calls.stream().filter(REFUND::equals).count(),"the repeated request looked the refund up");
    }
    @Test void refundThatNeverReachedTheProviderCanBeRepeated() throws Exception {
        paidOrder();
        server.faults.put(REFUND,DOWN);
        call("POST",refundPath(),"admin",refundInput("refund-request-1",500),502);
        recover();
        assertEquals("requested",doc(order(),"refund_request").get("status"),"recovery never sends a refund by itself");
        assertEquals(0,server.refunds.size());
        server.refundState="processed";
        call("POST",refundPath(),"admin",refundInput("refund-request-1",500),200);
        assertEquals(500,number(order(),"refunded_paise",0));
    }
    @Test void failedRefundIsReportedToTheAdministrator() throws Exception {
        paidOrder();
        server.faults.put(REFUND,LOST);
        call("POST",refundPath(),"admin",refundInput("refund-request-1",500),502);
        var refund=server.refunds.values().iterator().next();
        event("razorpay","refund.failed","refund",new Document(refund).append("status","failed"),200);
        assertFalse(order().containsKey("refund_request"));
        assertEquals(0,number(order(),"refunded_paise",0));
        assertEquals(1,b.views.getCollection("notifications").countDocuments(new Document("user_id","admin").append("title","Refund failed")));
    }
    @Test void receiptOfThePreviousApplicationCanBeRefundedOnlyInItsOwnAccount() throws Exception {
        paidOrder();
        var known=order();
        b.orders.updateOne(new Document(),new Document("$unset",new Document("key_id","").append("provider_order_id","")));
        server.refundState="processed";
        call("POST",refundPath(),"admin",refundInput("refund-request-1",500),200);
        b.orders.updateOne(new Document(),new Document("$set",new Document("razorpay_order_id","order_other")));
        call("POST",refundPath(),"admin",refundInput("refund-request-2",500),409);
        b.orders.updateOne(new Document(),new Document("$set",new Document("razorpay_order_id",known.get("razorpay_order_id")).append("transaction_id","pay_foreign")));
        call("POST",refundPath(),"admin",refundInput("refund-request-2",500),409);
        assertEquals(1,server.refunds.size());
    }
    @Test void concurrentRefundRequestsReturnTheMoneyOnce() throws Exception {
        paidOrder();
        server.refundState="processed";
        try (var pool=Executors.newFixedThreadPool(6)) {
            var jobs=new ArrayList<Future<Integer>>();
            for (int n=0;n<6;n++) { String id="parallel-refund-"+n; jobs.add(pool.submit(()->send("POST",refundPath(),"admin",refundInput(id,1180)).statusCode())); }
            var codes=new ArrayList<Integer>();
            for (var job:jobs) codes.add(job.get());
            assertEquals(1,Collections.frequency(codes,200),codes.toString());
        }
        assertEquals(1,server.refunds.size());
        assertEquals(1180,number(order(),"refunded_paise",0));
    }
    @Test void unrelatedEventsOfTheSameAccountAreAccepted() throws Exception {
        event("razorpay","payment.captured","payment",new Document("id","pay_link").append("order_id",null).append("status","captured"),200);
        event("razorpayx","payout.processed","payout",new Document("id","pout_manual").append("reference_id",null).append("status","processed"),200);
        event("razorpayx","transaction.created",null,null,200);
    }
    @Test void orderLostBeforeTheProviderAnsweredFreesTheCheckout() throws Exception {
        checkout();
        b.orders.updateOne(new Document(),new Document("$set",new Document("status","creating")).append("$unset",new Document("provider_order_id","").append("razorpay_order_id","")));
        call("POST","client/audits/audit/payment-order","client",new Document("service","expert").append("expected_paise",1180),409);
        recover();
        assertNotNull(checkout().get("order_id"));
        assertEquals(1,b.orders.countDocuments(new Document("status","create_failed")));
    }
    @Test void checksSlowDownAndStop() throws Exception {
        checkout();
        String old="2020-01-01T00:00:00Z";
        b.orders.updateOne(new Document(),new Document("$set",new Document("updated_at",old)));
        var clock=java.time.Instant.now();
        recovery.run(clock);
        recovery.run(clock.plusSeconds(60));
        assertEquals(1,number(doc(order(),"recovery"),"checks",0));
        for (int day=1;day<=40;day++) recovery.run(clock.plusSeconds(86400L*day));
        assertEquals(20,number(doc(order(),"recovery"),"checks",0));
    }

    @Test void transferWithALostAnswerStaysReservedAndIsFoundAgain() throws Exception {
        var input=earning();
        server.faults.put(PAYOUT,LOST);
        call("POST","admin/portal/payouts","admin",input,502);
        assertEquals("needs_reconciliation",b.payouts.find().first().get("status"));
        assertEquals("processing",b.earnings.find().first().get("status"));
        call("POST","admin/portal/payouts","admin",input,409);
        server.payouts.values().forEach(p -> p.append("status","processed").append("utr","UTR-1"));
        recover();
        assertEquals("processed",b.payouts.find().first().get("status"));
        assertEquals(List.of("paid","UTR-1"),List.of(b.earnings.find().first().get("status"),b.earnings.find().first().get("utr")));
        assertEquals(1,server.payouts.size());
        assertFalse(send("GET","admin/portal/payouts","admin",null).body().contains("recovery"));
    }
    @Test void refusedTransferReleasesTheEarnings() throws Exception {
        var input=earning();
        server.faults.put(PAYOUT,REFUSED);
        call("POST","admin/portal/payouts","admin",input,502);
        assertEquals("failed",b.payouts.find().first().get("status"));
        assertEquals("approved",b.earnings.find().first().get("status"));
        call("POST","admin/portal/payouts","admin",input,200);
        assertEquals(1,server.calls.stream().filter("POST contacts"::equals).count(),"the saved destination is used again");
        var sent=server.payouts.values().iterator().next();
        assertEquals(List.of(true,"IMPS",10000),List.of(sent.get("queue_if_low_balance"),sent.get("mode"),sent.get("amount")));
        String account=send("GET","reviewer/account","reviewer",null).body();
        assertFalse(account.contains("razorpay_fund")||account.contains("fa_"));
        call("PUT","reviewer/payout-profile","reviewer",new Document("account_holder_name","Sample Holder").append("upi_id","sample@bank"),200);
        assertFalse(doc(b.users.find(new Document("id","reviewer")).first(),"payout_profile").containsKey("razorpay_fund_account_id"));
        sent.put("status","reversed");
        recover();
        assertEquals("approved",b.earnings.find().first().get("status"));
        call("POST","admin/portal/payouts","admin",input,200);
        assertTrue(server.payouts.values().stream().anyMatch(p -> "UPI".equals(p.get("mode"))));
    }
    @Test void batchInterruptedBeforeTheTransferIsReleased() throws Exception {
        earning();
        b.payouts.insertOne(new Document("id","batch").append("provider","razorpayx").append("status","reserving").append("reviewer_id","reviewer").append("amount_paise",10000));
        b.earnings.updateOne(new Document(),new Document("$set",new Document("status","processing").append("payout_id","batch").append("payout_reserved_at",now())));
        recovery.run(java.time.Instant.now());
        assertEquals("processing",b.earnings.find().first().get("status"),"a fresh reservation is left alone");
        recover();
        assertEquals("approved",b.earnings.find().first().get("status"));
        assertEquals(0,server.payouts.size());
    }
    @Test void processedBatchCompletesItsEarnings() throws Exception {
        earning();
        b.payouts.insertOne(new Document("id","batch").append("provider","manual").append("status","processed").append("reviewer_id","reviewer")
                .append("amount_paise",10000).append("utr","UTR-7").append("manual_reference","UTR-7").append("paid_at",now()));
        b.earnings.updateOne(new Document(),new Document("$set",new Document("status","processing").append("payout_id","batch").append("payout_reserved_at",now())));
        recover();
        assertEquals("paid",b.earnings.find().first().get("status"));
    }
    @Test void receiptNamesTheCustomerAndReadsOlderRecords() {
        var owner=new Document("name","Sample Client").append("email","client@example.org").append("public_id","CWC-1");
        var old=new Document("id","legacy-order").append("kind","reviewer_monthly_plan").append("amount_paise",11800).append("provider","qr").append("payment_id","ref-1")
                .append("quote",new Document("base_paise",10000).append("tax_paise",1800).append("gst_rate",18.0)).append("refunded_paise",1800);
        var lines=PaymentApi.receiptLines(old,"CW-LEGACY-O",owner);
        for (String line:List.of("Customer     Sample Client","Service     Reviewer Monthly Plan","Method     QR / UPI","Reference     ref-1","Subtotal     INR 100.00",
                "GST (18%)     INR 18.00","Collected     INR 118.00","Refunded     INR 18.00","Net     INR 100.00","Status     PAID, PARTLY REFUNDED"))
            assertTrue(lines.contains(line),lines.toString());
        assertTrue(PaymentApi.receiptLines(new Document("id","x").append("amount_paise",500),"CW-X",new Document()).contains("Subtotal     INR 5.00"));
    }
    @Test void valuesConvertedFromThePreviousApplicationCanBeOpened() {
        // Written by the migration module with an all-zero key. Its own test uses the same text.
        assertEquals("sample@bank",b.open("profile:u1","AAECAwQFBgcICQoL.8+lSMWOS+pe2JzqKkWe7fgsCyffav7XW7ZiFZv1Zak3A157ELwReiVakkuTb0CxnRtat2on44bKA2X82YuPsz+QW0POxM3vBNrfM1ZM50lxd2cciyXagH0W3yARfquRkxGSZG/TVf71swWJn/dYoCIYVwjUnEVfgUjG4").get("upi_id"));
    }
}
