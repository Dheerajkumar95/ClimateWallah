package com.climatewallah.payments;

import org.bson.Document;
import java.util.*;
import java.net.*;
import java.net.http.*;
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
                }else if(path.endsWith("/refund"))result.append("id","rfnd_123").append("status","pending");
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
        p.add("cw.pay.uri",()->"mongodb://127.0.0.1:"+System.getenv().getOrDefault("CW_TEST_PORT","27017"));
        p.add("cw.pay.identity-port",()->fixture.getAddress().getPort());
        p.add("cw.pay.fixture-port",()->fixture.getAddress().getPort());
        p.add("CW_PAY_PREVIEW_KEY",()->Base64.getEncoder().encodeToString(new byte[32]));
        p.add("CW_PAY_PREVIEW_X_SECRET",()->"xfixture");
    }
    @AfterAll static void stop(){fixture.stop(0);}
    @Autowired Billing b;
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
}
