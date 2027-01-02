package com.climatewallah.payments;

import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.payments.Billing.*;

/** The complete way of the money: checkout, confirmation, refund and transfer. Runs against the stand-in, and against a test account when one is approved. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("payments-preview")
abstract class ProviderCase {
    static final FakeRazorpay server=new FakeRazorpay();
    @Autowired Billing b;
    @Autowired Recovery recovery;
    @LocalServerPort int port;
    final HttpClient http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    static void common(DynamicPropertyRegistry p,String database) {
        p.add("cw.pay.database",()->database);
        p.add("cw.pay.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        p.add("cw.pay.identity-port",server::port);
        p.add("cw.reminders.first",()->"PT24H");
        p.add("CW_PAY_PREVIEW_KEY",()->Base64.getEncoder().encodeToString(new byte[32]));
        p.add("CW_PAY_PREVIEW_X_SECRET",()->"xfixture");
    }
    @BeforeEach void seed() {
        server.reset();
        drop();
        b.settings.insertOne(new Document("id","billing").append("paid_mode",false).append("energy_expert_paise",1000).append("gst_rate",18));
        for (String role:List.of("reviewer","client")) b.users.insertOne(new Document("id",role).append("name","Sample "+role).append("email",role+"@example.org")
                .append("role",role).append("active",true).append("reviewer_status","approved"));
        b.projects(true).insertOne(new Document("id","audit").append("client_id","client").append("status","draft"));
    }
    @AfterEach void clear() { drop(); }
    private void drop() {
        for (var base:List.of(b.db,b.cert,b.energy,b.identity,b.views))
            for (var name:base.listCollectionNames()) base.getCollection(name).deleteMany(new Document());
    }
    HttpResponse<String> send(String method,String path,String who,Document data) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path)).header("Cookie","access_token="+who+"; csrf_token=test")
                .header("X-CSRF-Token","test").header("Content-Type","application/json")
                .method(method,HttpRequest.BodyPublishers.ofString(data==null?"":data.toJson())).build(),HttpResponse.BodyHandlers.ofString());
    }
    Document call(String method,String path,String who,Document data,int code) throws Exception {
        var reply=send(method,path,who,data);
        assertEquals(code,reply.statusCode(),path+" "+reply.body());
        return reply.body().startsWith("{")?Document.parse(reply.body()):new Document("text",reply.body());
    }
    void keys(String id,String secret) throws Exception {
        call("PUT","admin/portal/payment-settings","admin",new Document("mode","live").append("revision",0).append("confirm_live",true)
                .append("key_id",id).append("key_secret",secret).append("payment_webhook_secret","hook"),200);
    }
    Document checkout() throws Exception {
        return call("POST","client/audits/audit/payment-order","client",new Document("service","expert").append("expected_paise",1180),200);
    }
    Document order() { return b.orders.find().first(); }
    /** Every record is due, whenever it was last checked. */
    void recover() {
        for (var rows:List.of(b.orders,b.payouts)) rows.updateMany(new Document(),new Document("$unset",new Document("recovery","")));
        String old=Instant.now().minus(Duration.ofHours(1)).toString();
        for (var rows:List.of(b.orders,b.payouts)) rows.updateMany(new Document(),new Document("$set",new Document("updated_at",old)));
        b.orders.updateMany(new Document("refund_request",new Document("$ne",null)),new Document("$set",new Document("refund_request.at",old)));
        b.earnings.updateMany(new Document("payout_reserved_at",new Document("$ne",null)),new Document("$set",new Document("payout_reserved_at",old)));
        recovery.run(Instant.now());
    }
    Document refundInput(String id,long amount) {
        return new Document("request_id",id).append("amount_paise",amount).append("reason","Synthetic check").append("confirmed",true);
    }
    String refundPath() { return "admin/portal/transactions/"+order().get("id")+"/refund"; }
    /** One approved earning of a finished project, with a destination for the transfer. */
    Document earning() throws Exception {
        call("PUT","reviewer/payout-profile","reviewer",new Document("account_holder_name","Sample Holder").append("account_number","123456789012")
                .append("confirm_account_number","123456789012").append("ifsc","HDFC0000001"),200);
        b.projects(false).insertOne(new Document("id","done").append("status","certified").append("reviewer_id","reviewer").append("forwarded_by","reviewer"));
        b.earnings.insertOne(new Document("id","earning").append("project_id","done").append("kind","project_review").append("status","approved")
                .append("reviewer_id","reviewer").append("base_paise",10000).append("gst_rate",0).append("gross_paise",10000));
        return new Document("reviewer_id","reviewer").append("earning_ids",List.of("earning"));
    }
    void refundJourney() throws Exception {
        call("POST",refundPath(),"admin",refundInput("journey-refund-1",180),200);
        for (int n=0;n<30 && number(order(),"refunded_paise",0)==0;n++) { recover(); Thread.sleep(waiting()); }
        assertEquals(180,number(order(),"refunded_paise",0));
        assertFalse(order().containsKey("refund_request"));
        assertEquals("paid",order().get("status"));
        assertEquals("processed",call("POST",refundPath(),"admin",refundInput("journey-refund-1",180),200).get("status"),"the same request never refunds twice");
        call("POST",refundPath(),"admin",refundInput("journey-refund-2",1180),409);
    }
    long waiting() { return 1; }
}
