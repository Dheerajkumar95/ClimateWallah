package com.climatewallah.payments;

import org.bson.Document;
import java.util.*;
import java.net.*;
import java.net.http.*;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.payments.Billing.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("payments-preview")
@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO",matches="true")
class PaymentsHttpTest {
    static final String db="cw_pay_preview_t"+uid().substring(0,8);
    static final com.sun.net.httpserver.HttpServer fixture=start();
    static volatile Document payment;
    static com.sun.net.httpserver.HttpServer start(){
        try{
            var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",x->{
                String path=x.getRequestURI().getPath();
                var result=new Document();
                if(path.equals("/internal/payments/authorize")){
                    String id=x.getRequestHeaders().getFirst("Authorization").substring(7);
                    result.append("id",id).append("role",id.equals("other")?"client":id);
                }else if(path.equals("/v1/orders")&&x.getRequestMethod().equals("POST")){
                    result=Document.parse(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8))
                            .append("id","order_"+uid().replace("-","")).append("status","created");
                }else if(path.endsWith("/refund"))result.append("id","rfnd_123").append("status","pending")
                        .append("amount",5000).append("payment_id","pay_capture").append("currency","INR");
                else if(path.startsWith("/v1/payments/"))result=payment;
                else result.append("items",List.of());
                byte[] raw=Gateway.bytes(result.toJson());
                x.sendResponseHeaders(200,raw.length);
                try(var out=x.getResponseBody()){out.write(raw);}
            });
            server.start();return server;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    @DynamicPropertySource static void props(DynamicPropertyRegistry p){
        p.add("cw.pay.database",()->db);
        // The mail server is stopped on purpose. Delivery is covered by the browser comparison.
        p.add("EMAIL_ENABLED",()->"true");
        p.add("SMTP_HOST",()->"127.0.0.1");
        p.add("SMTP_PORT",()->"1");
        p.add("SMTP_USERNAME",()->"desk@example.org");
        p.add("SMTP_PASSWORD",()->"synthetic");
        p.add("CW_MAIL_PREVIEW_RECIPIENT",()->"reviewer@example.org");
        p.add("FRONTEND_URL",()->"https://example.org");
        p.add("cw.reminders.first",()->"PT24H");
        p.add("cw.pay.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        p.add("cw.pay.identity-port",()->fixture.getAddress().getPort());
        p.add("cw.pay.fixture-port",()->fixture.getAddress().getPort());
        p.add("CW_PAY_PREVIEW_KEY",()->Base64.getEncoder().encodeToString(new byte[32]));
        p.add("CW_PAY_PREVIEW_X_SECRET",()->"xfixture");
    }
    @AfterAll static void stop(){fixture.stop(0);}
    @Autowired Billing b;
    @Autowired PlanReminders reminders;
    @LocalServerPort int port;
    final HttpClient http=HttpClient.newHttpClient();
    @BeforeEach void seed(){
        b.settings.deleteMany(new Document());
        b.settings.insertOne(new Document("id","billing").append("paid_mode",false));
        for(String role:List.of("reviewer","auditor","client","other"))b.users.insertOne(new Document("id",role).append("name",role)
                .append("role",role.equals("other")?"client":role).append("active",true).append(role+"_status","approved").append("requires_subscription",true));
        b.projects(false).insertOne(new Document("id","hq").append("client_id","client").append("status","draft")
                .append("building_info",new Document("built_up_area",1000)));
    }
    @AfterEach void clear(){
        assertEquals(db,b.db.getName());
        for(var base:List.of(b.db,b.cert,b.energy,b.identity,b.views))
            for(var name:base.listCollectionNames())base.getCollection(name).deleteMany(new Document());
    }
    HttpRequest.Builder req(String path,String who){
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path))
                .header("Cookie","access_token="+who+"; csrf_token=test").header("X-CSRF-Token","test");
    }
    String call(String method,String path,String who,Document data,int code)throws Exception{
        var response=http.send(req(path,who).header("Content-Type","application/json")
                .method(method,HttpRequest.BodyPublishers.ofString(data==null?"":data.toJson())).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(code,response.statusCode(),path+" "+response.body());return response.body();
    }
    Document live()throws Exception{
        var data=new Document("mode","live").append("revision",0).append("confirm_live",true)
                .append("key_id","rzp_test_fixture_001").append("key_secret","fixturesecret").append("payment_webhook_secret","fixturehook");
        var response=call("PUT","admin/portal/payment-settings","admin",data,200);
        assertFalse(response.contains("fixturesecret"));assertFalse(response.contains("fixturehook"));
        return data;
    }
    @Test void settingsAndFreeAccess()throws Exception{
        call("GET","admin/portal/payment-settings","client",null,403);
        assertTrue(call("GET","reviewer/plan-quote","auditor",null,200).contains("complimentary"));
        call("PUT","admin/portal/billing-settings","admin",new Document("paid_mode",true),400);
        var data=live();
        call("PUT","admin/portal/payment-settings","admin",data,409);
        call("PUT","admin/portal/payment-settings","admin",new Document("mode","test").append("revision",1),200);
        assertFalse(yes(b.policy(),"paid_mode"));
        assertEquals(0,b.orders.countDocuments());
    }
    @Test void stalePricesAndTax()throws Exception{
        live();
        var tier=new Document("id","a").append("label","Tier A").append("max_sqft",20000).append("base_paise",10000).append("expert_paise",20000);
        var patch=new Document("area_tiers",List.of(tier)).append("price_revision",0);
        call("PUT","admin/portal/billing-settings","admin",patch,200);
        call("PUT","admin/portal/billing-settings","admin",patch,409);
        String path="client/projects/hq/review-quote";
        call("GET",path,"other",null,404);
        assertEquals(11800,number(Document.parse(call("GET",path,"client",null,200)),"total_paise",0));
        assertEquals(23600,number(Prices.service(b,b.policy(),b.projects(false).find().first(),false,true),"total_paise",0));
    }
    String sign(String secret,String body)throws Exception{
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(Gateway.bytes(secret),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(Gateway.bytes(body)));
    }
    void webhook(String event,String type,Document value,int code)throws Exception{
        var payload=new Document("event",event).append("payload",new Document(type,new Document("entity",value)));
        String raw=payload.toJson();
        var request=req("webhooks/razorpay","none").header("X-Razorpay-Signature",sign("fixturehook",raw))
                .POST(HttpRequest.BodyPublishers.ofString(raw)).build();
        var res=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertEquals(code,res.statusCode(),res.body());
    }
    @Test void checkoutReplayWrongAmountAndRefund()throws Exception{
        String path="client/projects/hq/payment-order";
        var data=new Document("service","expert").append("expected_paise",23600);
        call("POST",path,"client",data,409);
        assertEquals(0,b.orders.countDocuments());
        live();
        var tier=new Document("id","a").append("label","A").append("max_sqft",20000).append("base_paise",10000).append("expert_paise",20000);
        call("PUT","admin/portal/billing-settings","admin",new Document("area_tiers",List.of(tier)),200);
        call("POST",path,"other",data,404);
        call("POST",path,"client",new Document(data).append("expected_paise",1),409);
        var order=Document.parse(call("POST",path,"client",data,200));
        String oid=order.getString("order_id"),id=order.getString("internal_id");
        assertEquals(oid,Document.parse(call("POST",path,"client",data,200)).get("order_id"));
        assertEquals(1,b.orders.countDocuments());
        call("GET","payments/orders/"+id+"/status","other",null,404);
        payment=new Document("id","pay_capture").append("status","captured").append("order_id",oid).append("amount",400).append("currency","INR");
        var proof=new Document("razorpay_order_id",oid).append("razorpay_payment_id","pay_capture").append("razorpay_signature","0".repeat(64));
        call("POST","payments/verify","client",proof,400);
        proof.put("razorpay_signature",sign("fixturesecret",oid+"|pay_capture"));
        call("POST","payments/verify","client",proof,409);
        webhook("payment.failed","payment",payment,200);
        payment.put("amount",23600);
        call("POST","payments/verify","client",proof,200);
        webhook("order.paid","payment",payment,200);
        webhook("payment.failed","payment",payment,200);
        assertEquals("paid",b.orders.find().first().get("status"));
        assertEquals("paid",doc(b.projects(false).find().first(),"review_payment").get("status"));
        call("GET","client/invoices/"+id+"/pdf","other",null,404);
        var pdf=http.send(req("client/invoices/"+id+"/pdf","client").build(),HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,pdf.statusCode());assertEquals((byte)'%',pdf.body()[0]);
        String request="admin/portal/transactions/"+id+"/refund";
        var refundInput=new Document("request_id","refund-request-123").append("reason","Test only").append("confirmed",true).append("amount_paise",5000);
        call("POST",request,"client",refundInput,403);
        call("POST",request,"admin",refundInput,200);
        call("POST",request,"admin",new Document(refundInput).append("request_id","other-request"),409);
        assertEquals(0,number(b.orders.find().first(),"refunded_paise",0));
        var refund=new Document("id","rfnd_123").append("payment_id","pay_capture").append("amount",5000).append("status","processed").append("currency","INR");
        webhook("refund.processed","refund",refund,200);
        webhook("refund.processed","refund",refund,200);
        webhook("refund.processed","refund",new Document(refund).append("id","rfnd_2").append("amount",19000),409);
        assertTrue(call("POST",request,"admin",refundInput,200).contains("processed"));
        assertEquals(5000,number(b.orders.find().first(),"refunded_paise",0));
    }
    @Test void duplicateCallbacksDoNotExtendPlanTwice()throws Exception{
        live();
        for(String role:List.of("reviewer","auditor")){
            String url=role.equals("reviewer")?"reviewer/plan-order":"professional/auditor-order";
            var input=new Document("expected_days",30).append("expected_limit",0).append("expected_paise",35282);
            var order=Document.parse(call("POST",url,role,input,200));
            var paid=new Document("order_id",order.get("order_id")).append("amount",35282).append("currency","INR")
                    .append("status","captured").append("id","pay_"+role);
            webhook("payment.captured","payment",paid,200);
            webhook("payment.captured","payment",paid,200);
            var u=b.users.find(new Document("id",role)).first();
            assertEquals(1,u.getList("applied_plan_orders",String.class).size());
            call("POST",url,role,input,409);
            assertTrue(yes(Document.parse(call("GET","professional/plan",role,null,200)),"active"));
        }
    }
    @Test void financeReportScopeAndSafeExport()throws Exception{
        b.orders.insertOne(new Document("id","order").append("owner_id","client").append("status","paid").append("kind","client_review_fee")
                .append("amount_paise",12000).append("refunded_paise",2000).append("transaction_id","=invalid").append("currency","INR")
                .append("created_at","2026-01-31T20:00:00Z"));
        String path="admin/portal/billing-report";
        call("GET",path,"client",null,403);
        var summary=Document.parse(call("GET",path+"?state=refunded&start=2026-02-01&q=client","admin",null,200));
        assertEquals(1,number(summary,"total",0));
        assertEquals(2000,number(summary.getList("groups",Document.class).getFirst(),"refund",0));
        assertTrue(call("GET",path+"/export","admin",null,200).contains("'=invalid"));
        call("GET",path+"?start=2026-05-01&end=2026-01-01","admin",null,422);
    }
    @Test void documentsAndAccountIsolation()throws Exception{
        String path="reviewer/onboarding/";
        b.users.updateOne(new Document("id","reviewer"),new Document("$set",new Document("reviewer_status","pending_documents").append("email","reviewer@example.org")));
        var consent=new Document("guidelines_accepted",true).append("declaration_accepted",true);
        call("POST",path+"submit","reviewer",consent,400);
        for(String type:List.of("identity","qualification")){
            var form="--cw\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sample.pdf\"\r\nContent-Type: application/pdf\r\n\r\n%PDF-test\r\n--cw--\r\n";
            var res=http.send(req(path+"documents?document_type="+type,"reviewer").header("Content-Type","multipart/form-data; boundary=cw")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,res.statusCode(),res.body());
            String id=Document.parse(res.body()).getString("id");
            call("GET","reviewer/documents/"+id,"auditor",null,403);
            call("GET","admin/portal/reviewer-documents/"+id,"admin",null,200);
        }
        call("POST",path+"submit","reviewer",consent,200);
        call("POST","admin/portal/reviewer-applications/reviewer/decision","admin",new Document("decision","approved"),200);
        var letter=b.db.getCollection("outgoing_mail").find(new Document("user_id","reviewer")).first();
        assertEquals("ClimateWallah reviewer account approved",letter.get("subject"));
        assertTrue(letter.getString("text").contains("Login: https://example.org/portal/login"));
        var d=new Document("account_holder_name","Sample Only").append("account_number","123456789").append("confirm_account_number","123456789").append("ifsc","ABCD0123456");
        call("PUT","reviewer/payout-profile","reviewer",d,200);
        for(String url:List.of("reviewer/account","admin/portal/reviewer-applications")){
            String response=call("GET",url,url.startsWith("admin")?"admin":"reviewer",null,200);
            assertFalse(response.contains("encrypted"));assertFalse(response.contains("123456789"));assertTrue(response.contains("6789"));
        }
    }
    @Test void plansAreAnnouncedOnceBeforeTheyEnd(){
        b.identity.getCollection("admins").insertOne(new Document("id","admin"));
        var notices=b.views.getCollection("notifications");
        var now=Instant.now();
        var seconds=Map.of("reviewer",3*86400-60,"auditor",-60);
        seconds.forEach((id,left)->b.users.updateOne(new Document("id",id),new Document("$set",new Document("subscription",
                new Document("status","active").append("ends_at",now.plusSeconds(left).toString())))));
        reminders.run();
        assertEquals(0,notices.countDocuments(),"the free mode has no plans");
        b.settings.updateOne(new Document("id","billing"),new Document("$set",new Document("paid_mode",true).append("reviewer_monthly_plan_paise",29900)));
        reminders.run();
        reminders.run();
        assertEquals("Your professional plan expires in 3 day(s). Renew it to keep receiving assignments.",notices.find(new Document("user_id","reviewer")).first().get("message"));
        assertEquals("Professional plan expired",notices.find(new Document("user_id","auditor")).first().get("title"));
        assertEquals(2,notices.countDocuments(new Document("user_id","admin")));
        assertEquals(4,notices.countDocuments());
        b.users.updateMany(new Document(),new Document("$set",new Document("subscription.ends_at",now.plusSeconds(5*86400).toString())));
        reminders.run();
        assertEquals(4,notices.countDocuments(),"five days before the end nothing is sent");
    }
    @Test void finalAssignmentAndSinglePayout()throws Exception{
        String url="admin/portal/payouts",approval=url+"/earnings/earning/approve";
        var change=new Document("base_paise",11000);
        call("POST",approval,"admin",change,409);
        live();
        var profile=new Document("account_holder_name","Sample").append("upi_id","sample@bank");
        call("PUT","reviewer/payout-profile","reviewer",profile,200);
        b.projects(false).updateOne(new Document("id","hq"),new Document("$set",new Document("status","certified").append("reviewer_id","reviewer")
                .append("forwarded_by","reviewer").append("assignment_version",2)));
        b.earnings.insertOne(new Document("id","earning").append("project_id","hq").append("kind","project_review").append("status","pending")
                .append("base_paise",10000).append("gst_rate",18).append("reviewer_id","reviewer").append("assignment_version",1));
        call("POST",approval,"admin",change,409);
        b.earnings.updateOne(new Document("id","earning"),new Document("$set",new Document("assignment_version",2)));
        call("POST",approval,"admin",change,422);
        call("POST",approval,"admin",change.append("reason","Adjusted after review"),200);
        call("POST",approval,"admin",change,409);
        var data=new Document("reviewer_id","reviewer").append("earning_ids",List.of("earning"));
        var payout=Document.parse(call("POST",url,"admin",data,200));
        assertEquals(12980,number(payout,"amount_paise",0));
        call("POST",url,"admin",data,409);
        var ref=new Document("utr","TEST-123");
        String mark=url+"/"+payout.getString("id")+"/mark-paid";
        call("POST",mark,"reviewer",ref,403);
        call("POST",mark,"admin",ref,200);
        call("POST",mark,"admin",ref,200);
        call("POST",mark,"admin",ref.append("utr","TEST-456"),409);
        assertEquals("paid",b.earnings.find().first().get("status"));
    }
    @Test void signedPayoutReversalAndStaleEvents()throws Exception{
        b.payouts.insertOne(new Document("id","batch").append("provider","razorpayx").append("status","queued").append("reviewer_id","reviewer").append("amount_paise",400));
        b.earnings.insertOne(new Document("id","entry").append("payout_id","batch").append("status","processing"));
        var e=new Document("id","pout_123").append("reference_id","batch").append("amount",400).append("currency","INR");
        for(String state:List.of("processed","reversed","processed")){
            var raw=new Document("payload",new Document("payout",new Document("entity",e.append("status",state)))).toJson();
            var response=http.send(req("webhooks/razorpayx","none").header("X-Razorpay-Signature",sign("xfixture",raw))
                    .POST(HttpRequest.BodyPublishers.ofString(raw)).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode(),response.body());
        }
        assertEquals("approved",b.earnings.find().first().get("status"));
        assertEquals("reversed",b.payouts.find().first().get("status"));
    }
    @Test void cancelledCheckoutAndLateCapture()throws Exception{
        live();
        call("PUT","admin/portal/billing-settings","admin",new Document("energy_expert_paise",1000),200);
        b.projects(true).insertOne(new Document("id","audit").append("client_id","client").append("status","draft"));
        var order=Document.parse(call("POST","client/audits/audit/payment-order","client",
                new Document("expected_paise",1180).append("service","expert"),200));
        var request=new Document("confirmed",true).append("reason","Client request");
        call("POST","admin/portal/transactions/"+order.get("internal_id")+"/cancel","admin",request,200);
        webhook("payment.captured","payment",new Document("order_id",order.get("order_id")).append("id","pay_late")
                .append("amount",1180).append("currency","INR").append("status","captured"),200);
        assertEquals("needs_reconciliation",b.orders.find().first().get("status"));
        assertFalse(b.projects(true).find().first().containsKey("review_payment"));
    }
    @Test void rejectForgedWebhookAndMissingCsrf()throws Exception{
        live();
        var request=req("webhooks/razorpay","none").header("X-Razorpay-Signature","0".repeat(64))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertEquals(400,http.send(request,HttpResponse.BodyHandlers.ofString()).statusCode());
        var csrf=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/admin/portal/billing-settings"))
                .header("Cookie","access_token=admin").header("Content-Type","application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertEquals(403,http.send(csrf,HttpResponse.BodyHandlers.ofString()).statusCode());
        var policy=new Document("refund_policy","Contact support with your order reference.");
        call("PUT","admin/portal/billing-settings","client",policy,403);
        call("PUT","admin/portal/billing-settings","admin",policy,200);
        assertEquals(policy.get("refund_policy"),b.policy().get("refund_policy"));
        assertEquals(0,b.orders.countDocuments());
    }
}
