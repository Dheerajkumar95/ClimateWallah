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

import com.climatewallah.platform.web.*;
import org.springframework.beans.factory.annotation.Value;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.nio.charset.StandardCharsets;
import java.security.*;

abstract class Secured {
    final Billing b;
    Secured(Billing b){this.b=b;}
    @ModelAttribute void authenticate(HttpServletRequest req,HttpServletResponse res){
        req.setAttribute("actor",b.actor(req,res));
    }
}

@org.springframework.stereotype.Component
@Profile("payments-preview")
final class Billing implements AutoCloseable {
    final MongoClient client;
    final MongoDatabase db,identity,cert,energy,views;
    final MongoCollection<Document> orders,settings,users,earnings,payouts;
    final SessionClient sessions;
    final Gateway gateway;
    private final byte[] key;
    final String payoutSecret;
    final Letters letters;
    record Actor(String id,String role,boolean demo,boolean delegated,boolean billing,Set<String> blocked){
        /** Route access is decided by identity. These rules cover fields inside a permitted route. */
        boolean manages(String action){return !delegated||billing&&!blocked.contains(action);}
        void only(String... roles){check(List.of(roles).contains(role),FORBIDDEN);}
        void external(){check(!demo,FORBIDDEN);}
        void admin(){only("admin");external();}
    }
    Billing(@Value("${cw.pay.uri}") String uri,@Value("${cw.pay.database}") String database,
            @Value("${cw.pay.identity-port:18081}") int port,@Value("${cw.pay.fixture-port:0}") int fixture,
            @Value("${CW_PAY_PREVIEW_KEY:}") String secret,@Value("${CW_PAY_PREVIEW_X_SECRET:}") String payoutSecret,
            org.springframework.core.env.Environment env){
        Databases.writable(database,"pay");
        // Payment records stay on this machine. The access data of the database may stand in the address.
        if(!uri.matches("mongodb://([^@/,]+@)?(127[.]0[.]0[.]1|localhost):[0-9]{1,5}(/[?a-zA-Z0-9=&]*)?"))throw new IllegalArgumentException("Local database required");
        key=Base64.getDecoder().decode(secret);
        this.payoutSecret=payoutSecret;
        sessions=new SessionClient(port,SessionClient.Target.PAYMENTS);
        gateway=new Gateway(fixture);
        client=Mongo.open(uri);
        db=client.getDatabase(database);
        identity=client.getDatabase(Databases.neighbor(database,"identity"));
        users=identity.getCollection("users");
        letters=new Letters(new Mailer(env),db,users);
        cert=client.getDatabase(Databases.neighbor(database,"cert"));
        energy=client.getDatabase(Databases.neighbor(database,"energy"));
        views=client.getDatabase(Databases.neighbor(database,"views"));
        settings=db.getCollection("marketplace_settings");
        orders=db.getCollection("payment_orders");
        earnings=db.getCollection("reviewer_earnings");
        payouts=db.getCollection("payouts");
        for(var c:List.of(settings,orders,payouts,earnings))unique(c,"id");
        for(String field:List.of("request_key","provider_order_id","transaction_id","refunds.id","invoice_number"))unique(orders,field);
        unique(payouts,"manual_reference");
        orders.createIndex(new Document("owner_id",1).append("status",1).append("created_at",-1));
        orders.createIndex(new Document("created_at",-1).append("id",-1));
        orders.createIndex(new Document("status",1).append("paid_at",1));
        earnings.createIndex(new Document("reviewer_id",1).append("status",1));
        payouts.createIndex(new Document("reviewer_id",1).append("created_at",-1));
        settings.updateOne(eq("id","billing"),setOnInsert("paid_mode",false),new UpdateOptions().upsert(true));
    }
    private void unique(MongoCollection<Document> c,String field){
        com.climatewallah.platform.web.Indexes.unique(c,new Document(field,1),gt(field,""));
    }
    public void close(){letters.close();client.close();}
    /** The readiness check asks this connection. Billing itself closes it. */
    @org.springframework.context.annotation.Bean(destroyMethod="") MongoClient paymentClient(){return client;}
    static void check(boolean ok,org.springframework.http.HttpStatus code){if(!ok)throw new ResponseStatusException(code);}
    static void check(boolean ok,org.springframework.http.HttpStatus code,String reason){if(!ok)throw new ResponseStatusException(code,reason);}
    static String now(){return Instant.now().toString();}
    static String uid(){return UUID.randomUUID().toString();}
    static Document doc(Document d,String k){return d.get(k) instanceof Document v?v:new Document();}
    static boolean yes(Document d,String k){return Boolean.TRUE.equals(d.get(k));}
    static String str(Document d,String k,int min,int max){
        Object val=d.get(k);String s=val instanceof String t?t.strip():"";
        check((val==null||val instanceof String)&&s.length()>=min&&s.length()<=max,UNPROCESSABLE_ENTITY);return s;
    }
    static long number(Document d,String k,long fallback){return d.get(k) instanceof Number n?n.longValue():fallback;}
    static long integer(Document d,String k,long min,long max){
        check(d.get(k) instanceof Long||d.get(k) instanceof Integer,UNPROCESSABLE_ENTITY);
        long n=number(d,k,0);check(n>=min&&n<=max,UNPROCESSABLE_ENTITY);return n;
    }
    static Document pick(Document d,String keys){
        var out=new Document();for(String k:keys.split(" "))if(d.containsKey(k))out.put(k,d.get(k));return out;
    }
    static Document projection(String keys){
        var out=new Document("_id",0);for(String k:keys.split(" "))out.put(k,1);return out;
    }
    static Document found(Document d){check(d!=null,NOT_FOUND);return d;}
    Actor actor(HttpServletRequest req,HttpServletResponse res){
        var node=sessions.authorize(req,res);
        var a=new Actor(node.path("id").asString(""),node.path("role").asString(""),node.path("is_demo").asBoolean(false),
                node.path("delegated").asBoolean(false),"manage".equals(node.path("permissions").path("billing").asString("")),
                strings(node.path("blocked_actions")));
        check(!a.id.isBlank(),FORBIDDEN);a.only("client","admin","auditor","reviewer");return a;
    }
    private static Set<String> strings(tools.jackson.databind.JsonNode list){
        var out=new HashSet<String>();list.forEach(v->out.add(v.asString("")));return out;
    }
    Document person(Actor a){return found(users.find(and(eq("id",a.id),eq("role",a.role),ne("active",false))).first());}
    Document policy(){return found(settings.find(eq("id","billing")).first());}
    MongoCollection<Document> projects(boolean audit){return audit?energy.getCollection("energy_audits"):cert.getCollection("certification_projects");}
    /** The existing audit page reads these names. Metadata must never contain credentials. */
    void log(Actor a,String action,String type,String ref,String summary,Document metadata){
        var who=identity.getCollection("admins").find(eq("id",a.id)).projection(new Document("email",1)).first();
        db.getCollection("audit_logs").insertOne(new Document("id",uid()).append("actor_id",a.id)
                .append("actor_email",who==null?null:who.get("email")).append("actor_role",a.role).append("action",action)
                .append("entity_type",type).append("entity_id",ref).append("summary",summary).append("metadata",metadata)
                .append("created_at",now()));
    }
    static String rupees(long paise){return String.format(Locale.ROOT,"₹%,.2f",paise/100d);}
    /** Returns whether the notification is new. */
    boolean notify(String user,String id,String title,String message,String level){
        return views.getCollection("notifications").updateOne(eq("_id","pay:"+id),new Document("$setOnInsert",new Document("id",uid())
            .append("key",id).append("user_id",user).append("read",false).append("title",title).append("level",level)
            .append("message",message).append("created_at",now())),new UpdateOptions().upsert(true)).getUpsertedId()!=null;
    }
    private byte[] crypt(int mode,String context,byte[] data,byte[] iv){
        check(key.length==32,SERVICE_UNAVAILABLE);
        try{
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data);
        }catch(GeneralSecurityException e){throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
    }
    String seal(String context,Document d){
        byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);
        byte[] ciphertext=crypt(Cipher.ENCRYPT_MODE,context,d.toJson().getBytes(StandardCharsets.UTF_8),iv);
        return Base64.getEncoder().encodeToString(iv)+"."+Base64.getEncoder().encodeToString(ciphertext);
    }
    Document open(String context,String token){
        try{
            var pair=token.split("[.]");
            var raw=crypt(Cipher.DECRYPT_MODE,context,Base64.getDecoder().decode(pair[1]),Base64.getDecoder().decode(pair[0]));
            return Document.parse(new String(raw,StandardCharsets.UTF_8));
        }catch(RuntimeException e){throw new ResponseStatusException(SERVICE_UNAVAILABLE);}
    }
    Document credentials(Document policy){
        var g=doc(policy,"gateway");
        return g.get("credentials_encrypted")==null?new Document():open("gateway",g.getString("credentials_encrypted"));
    }
}
