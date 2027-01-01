package com.climatewallah.identity;

import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.bson.Document;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api")
final class Enrollment {
    private static final Set<String> TYPES=Set.of("Commercial","Residential","Hotel","Hospital");
    private final MongoDatabase db,cert;
    private final LoginService login;
    private final Sessions sessions;
    private final Clock clock;
    private final OtpDelivery delivery;
    private final SecureRandom random=new SecureRandom();
    private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder(12);

    Enrollment(MongoDatabase db,MongoClient client,LoginService login,Sessions sessions,Clock clock,OtpDelivery delivery) {
        if (!db.getName().matches("cw_identity_preview_[a-z0-9_]{1,30}")) throw new IllegalArgumentException("Isolated preview only");
        this.db=db;
        this.cert=client.getDatabase(db.getName().replace("cw_identity_","cw_cert_"));
        this.login=login;
        this.sessions=sessions;
        this.clock=clock;
        this.delivery=delivery;
        for (String group:List.of("client","reviewer","auditor","reset"))
            com.climatewallah.platform.web.Indexes.unique(pending(group),new Document(key(group),1),null);
        db.getCollection("email_limits").createIndex(new Document("until",1),new IndexOptions().expireAfter(0L,java.util.concurrent.TimeUnit.SECONDS));
        for (String field:List.of("email","public_id"))
            com.climatewallah.platform.web.Indexes.unique(db.getCollection("users"),new Document(field,1),gt(field,""));
    }

    @ModelAttribute void headers(HttpServletRequest request,HttpServletResponse response) { login.headers(response,request); }

    private MongoCollection<Document> pending(String role) {
        return db.getCollection(switch (role) {
            case "reviewer" -> "pending_reviewer_registrations";
            case "client" -> "pending_registrations";
            case "auditor" -> "energy_auditor_applications";
            case "reset" -> "pending_password_resets";
            default -> throw new IllegalArgumentException();
        });
    }
    private static String key(String role) { return "reset".equals(role)?"user_id":"email"; }

    private static String required(Map<String,Object> data,String field,int min,int max) {
        if (!(data.get(field) instanceof String value) || value.strip().length()<min || value.length()>max || value.indexOf(0)>=0)
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return value.strip();
    }

    static String email(Map<String,Object> data) {
        var email=required(data,"email",3,254).toLowerCase(Locale.ROOT);
        if (!email.matches("[a-z0-9._%+'-]+@(?:[a-z0-9-]+\\.)+[a-z0-9-]+")) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return email;
    }

    private static ResponseStatusException reject(org.springframework.http.HttpStatus status,String reason) {
        return new ResponseStatusException(status,reason);
    }
    private static final String TAKEN="An account with this email already exists.",TRIES="Too many verification attempts. Please try again later.",
            CODE="Invalid, expired or exhausted verification code";

    private static String password(Map<String,Object> data,int min) {
        if (!(data.get("password") instanceof String password)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        Accounts.strong(password,min);
        return password;
    }

    private static List<String> choices(Object raw,boolean codes) {
        if (!(raw instanceof List<?> list) || list.isEmpty() || list.size()>100) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        var accepted=new LinkedHashSet<String>();
        for (Object item:list) {
            if (!(item instanceof String value) || value.isBlank() || value.length()>100 || !codes && !TYPES.contains(value))
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            accepted.add(codes?value.strip().toUpperCase(Locale.ROOT):value);
        }
        return List.copyOf(accepted);
    }

    private void unique(String email) {
        for (var table:List.of("admins","users"))
            if (db.getCollection(table).find(eq("email",email)).projection(Projections.include("_id")).first()!=null)
                throw reject(CONFLICT,TAKEN);
    }

    private void limit(String label,int maximum) {
        var limits=db.getCollection("email_limits");
        var now=clock.instant();
        String key=Tokens.digest(label);
        limits.deleteOne(and(eq("_id",key),lte("until",Date.from(now))));
        var counter=limits.findOneAndUpdate(eq("_id",key),combine(inc("count",1),setOnInsert("until",Date.from(now.plusSeconds(60)))),
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        if (counter.getInteger("count")>maximum) throw new ResponseStatusException(TOO_MANY_REQUESTS);
    }

    private void send(String role,Document row,String ip,boolean resend) {
        var table=pending(role);
        var query=eq(key(role),row.get(key(role)));
        var prior=table.find(query).first();
        if (resend && prior==null) throw reject(NOT_FOUND,none(role));
        var now=clock.instant();
        if (prior!=null && prior.get("last_sent") instanceof String stamp && Instant.parse(stamp).plusSeconds(60).isAfter(now))
            throw reject(TOO_MANY_REQUESTS,"Please wait "+Math.max(1,60-Duration.between(Instant.parse(stamp),now).toSeconds())+" seconds before requesting another code.");
        int count=resend?prior.getInteger("resend_count",0)+1:0;
        if (count>5) throw reject(TOO_MANY_REQUESTS,TRIES);
        limit(role+":ip:"+ip,role.equals("auditor")?1:10);
        String nonce=UUID.randomUUID().toString();
        String otp=String.format(Locale.ROOT,"%06d",random.nextInt(1_000_000));
        if (resend && row.containsKey("otp_hash") && !Objects.equals(prior.get("otp_hash"),row.get("otp_hash")))
            throw new ResponseStatusException(CONFLICT);
        var change=new Document(row);
        change.remove("_id");
        change.append("nonce",nonce).append("state","pending").append("otp_hash",encoder.encode(otp))
                .append("last_sent",now.toString()).append("expires_at",now.plusSeconds(300).toString())
                .append("attempts",0).append("resend_count",count).append("created_at",now.toString());
        try {
            if (prior==null) table.insertOne(change);
            else if (table.replaceOne(and(query,eq("_id",prior.get("_id")),eq("otp_hash",prior.get("otp_hash"))),change)
                    .getMatchedCount()!=1) throw new ResponseStatusException(CONFLICT);
        } catch (MongoWriteException ex) {
            if (ex.getCode()==11000) throw new ResponseStatusException(TOO_MANY_REQUESTS);
            throw ex;
        }
        try { delivery.send(row.getString("email"),otp,role); }
        catch (RuntimeException failed) {
            if (prior==null) table.deleteOne(and(query,eq("nonce",nonce)));
            else table.replaceOne(and(query,eq("nonce",nonce)),prior);
            throw failed;
        }
    }

    private static final List<String> PERSONAL=List.of("phone","alternate_phone","gender","citizenship");

    /** Questions of the newer application form. The existing form does not send them, and the verification form asks again. */
    private static void applicant(Map<String,Object> body,Document row) {
        for (String key:PERSONAL) if (!row.containsKey(key) && body.get(key)!=null && !"".equals(body.get(key))) {
            String value=required(body,key,2,64);
            if (key.endsWith("phone") && !value.matches("[+]?[0-9 ()-]{8,20}")) throw reject(BAD_REQUEST,"Enter a valid phone number.");
            if (key.equals("gender") && !Set.of("female","male","other","undisclosed").contains(value)) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            row.put(key,value);
        }
    }

    private Document register(String role,Map<String,Object> body,HttpServletRequest request) {
        var email=email(body);
        limit("registration:"+request.getRemoteAddr(),20);
        unique(email);
        var row=new Document("name",required(body,"name",2,150)).append("email",email);
        if (role.equals("auditor")) {
            row.append("qualification",required(body,"qualification",2,500))
                    .append("credential",required(body,"credential",2,150)).append("specialization",required(body,"specialization",2,150))
                    .append("city",required(body,"city",2,100));
        } else {
            row.put("phone",required(body,"phone",2,64));
            if (role.equals("client")) row.put("organization",required(body,"organization",2,250));
            else {
                row.put("city",required(body,"city",2,100));
                for (var key:List.of("organization","specialisation")) if (body.get(key)!=null) row.put(key,required(body,key,0,500));
                if (!(body.getOrDefault("experience_years",0) instanceof Integer years) || years<0 || years>80)
                    throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
                var codes=choices(body.get("rating_systems"),true);
                if (cert.getCollection("certification_types").distinct("code",and(eq("active",true),in("code",codes)),String.class)
                        .into(new ArrayList<>()).size()!=codes.size()) throw reject(BAD_REQUEST,"Select only active certification systems.");
                row.append("experience_years",years).append("rating_systems",codes).append("project_types",choices(body.get("project_types"),false));
            }
            row.put("password_hash",encoder.encode(password(body,8)));
        }
        if (!role.equals("client")) applicant(body,row);
        send(role,row,request.getRemoteAddr(),false);
        if (role.equals("auditor")) return new Document("message","Verification code sent. Set your password and upload professional credentials after signing in.");
        return new Document("message","Verification code sent.").append("email",email).append("expires_in_minutes",5);
    }

    private static String none(String role) {
        return "client".equals(role)?"No pending registration. Please register again.":"No pending reviewer registration.";
    }

    private Document resend(String role,Map<String,Object> body,HttpServletRequest request) {
        var email=email(body);
        var row=pending(role).find(eq("email",email)).first();
        if (row==null) throw reject(NOT_FOUND,none(role));
        send(role,row,request.getRemoteAddr(),true);
        return new Document("message","A new verification code has been sent.").append("email",email);
    }

    private String nextId(String role) {
        if (role.equals("auditor")) {
            byte[] bytes=new byte[5];
            random.nextBytes(bytes);
            return "AUD-"+HexFormat.of().withUpperCase().formatHex(bytes);
        }
        String prefix=role.equals("client")?"CLI-":"REV-";
        var counters=db.getCollection("counters");
        String key="public_id:"+role;
        if (counters.find(eq("_id",key)).first()==null) {
            long highest=0;
            try (var cursor=db.getCollection("users").find(regex("public_id","^"+prefix+"[0-9]{6,12}$"))
                    .projection(Projections.include("public_id")).iterator()) {
                while (cursor.hasNext()) highest=Math.max(highest,Long.parseLong(cursor.next().getString("public_id").substring(4)));
            }
            counters.updateOne(eq("_id",key),max("seq",highest),new UpdateOptions().upsert(true));
        }
        var next=counters.findOneAndUpdate(eq("_id",key),inc("seq",1),new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return prefix+String.format(Locale.ROOT,"%06d",((Number)next.get("seq")).longValue());
    }

    private Map<String,Object> verify(String role,Map<String,Object> body,HttpServletResponse response) throws Exception {
        var email=email(body);
        String otp=required(body,"otp",6,6);
        if (!otp.matches("[0-9]{6}")) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        boolean auditor=role.equals("auditor");
        String secret=null;
        if (auditor) try {
            required(body,"password",12,128);
            secret=password(body,12);
        } catch (ResponseStatusException error) {
            if (!(body.get("password") instanceof String text) || text.length()<12) throw error;
            throw reject(BAD_REQUEST,"Use 12–72 bytes, uppercase, lowercase and a number");
        }
        var table=pending(role);
        var challenge=table.findOneAndUpdate(and(eq("email",email),lt("attempts",5),ne("state","claimed")),inc("attempts",1));
        if (challenge==null) {
            if (auditor) throw reject(BAD_REQUEST,CODE);
            throw table.find(eq("email",email)).first()==null?reject(NOT_FOUND,none(role)):reject(TOO_MANY_REQUESTS,TRIES);
        }
        var guard=and(eq("_id",challenge.get("_id")),eq("otp_hash",challenge.get("otp_hash")));
        var expires=Instant.parse(challenge.getString("expires_at"));
        if (!expires.isAfter(clock.instant())) {
            table.deleteOne(guard);
            if (auditor) throw reject(BAD_REQUEST,CODE);
            throw reject(GONE,role.equals("client")?"Code expired. Please request a new one.":"Code expired. Please register again.");
        }
        if (!encoder.matches(otp,challenge.getString("otp_hash"))) {
            int left=4-challenge.getInteger("attempts",0);
            if (auditor) throw reject(BAD_REQUEST,CODE);
            if (left<=0) throw reject(TOO_MANY_REQUESTS,TRIES);
            throw reject(BAD_REQUEST,(role.equals("client")?"Invalid code. ":"Invalid verification code. ")+left+" attempt(s) left.");
        }
        unique(email);
        var user=new Document();
        var fields=switch(role) {
            case "client" -> "email name phone organization password_hash";
            case "auditor" -> "email name qualification credential specialization city";
            default -> "email name phone city organization specialisation experience_years project_types rating_systems password_hash";
        };
        for (String key:fields.split(" ")) user.put(key,challenge.get(key));
        if (!role.equals("client")) for (String key:PERSONAL) if (challenge.get(key)!=null) user.put(key,challenge.get(key));
        if (role.equals("auditor")) user.append("password_hash",encoder.encode(secret)).append("auditor_status","pending").append("registration_source","self");
        if (role.equals("reviewer")) user.append("reviewer_status","pending_documents").append("requires_subscription",true).append("max_workload",5);
        if (!expires.isAfter(clock.instant()) || table.findOneAndDelete(guard)==null) throw new ResponseStatusException(CONFLICT);
        String stamp=clock.instant().toString();
        user.append("role",role).append("id",UUID.randomUUID().toString()).append("public_id",nextId(role))
                .append("email_verified",true).append("active",true).append("created_at",stamp).append("updated_at",stamp);
        try { db.getCollection("users").insertOne(user); }
        catch (MongoWriteException error) {
            if (error.getCode()==11000) throw reject(CONFLICT,TAKEN);
            throw error;
        }
        // An administrator may have been created with this address since the check above.
        if (db.getCollection("admins").find(or(eq("email",email),eq("login_id",email))).first()!=null) {
            db.getCollection("users").deleteOne(eq("id",user.get("id")));
            throw reject(CONFLICT,TAKEN);
        }
        sessions.start(user,response);
        var profile=login.profile(user);
        if (role.equals("client")) profile.put("is_demo",false);
        // The auditor screen reads the short account that FastAPI returned here.
        if (auditor) profile.keySet().retainAll(Set.of("id","role","public_id","name","email","auditor_status"));
        return profile;
    }

    private Document recover(Map<String,Object> body,HttpServletRequest req,boolean resend) {
        String id=required(body,"identifier",1,254).toLowerCase(Locale.ROOT);
        var user=db.getCollection("users").find(and(or(eq("email",id),eq("public_id",id.toUpperCase(Locale.ROOT))),
                in("role","client","auditor","reviewer"),ne("active",false))).projection(Projections.include("email","id")).first();
        var result=new Document("message","If the account exists, a verification code has been sent.").append("expires_in_minutes",5);
        if (user==null || !(user.get("email") instanceof String email)) return result;
        var row=new Document("email",email).append("user_id",user.get("id"));
        boolean renew=resend && pending("reset").find(eq("user_id",user.get("id"))).first()!=null;
        try { send("reset",row,req.getRemoteAddr(),renew); }
        catch (ResponseStatusException e) {
            if (!e.getStatusCode().equals(TOO_MANY_REQUESTS) && !e.getStatusCode().equals(SERVICE_UNAVAILABLE)) throw e;
        }
        return result;
    }

    @PostMapping("/auth/client/register")
    @ResponseStatus(ACCEPTED)
    Document registerClient(@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return register("client",body,request);
    }

    @PostMapping("/auth/client/verify-otp")
    Map<String,Object> verifyClient(@RequestBody Map<String,Object> body,HttpServletResponse response) throws Exception {
        return verify("client",body,response);
    }

    @PostMapping("/auth/client/resend-otp")
    Document resendClient(@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return resend("client",body,request);
    }

    @PostMapping("/auth/reviewer/register")
    @ResponseStatus(ACCEPTED)
    Document registerReviewer(@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return register("reviewer",body,request);
    }

    @PostMapping("/auth/reviewer/verify-otp")
    Map<String,Object> verifyReviewer(@RequestBody Map<String,Object> body,HttpServletResponse response) throws Exception {
        return verify("reviewer",body,response);
    }

    @PostMapping("/auth/reviewer/resend-otp")
    Document resendReviewer(@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return resend("reviewer",body,request);
    }

    @PostMapping("/energy/auditor/apply")
    @ResponseStatus(ACCEPTED)
    Document registerAuditor(@RequestBody Map<String,Object> body,HttpServletRequest request) {
        return register("auditor",body,request);
    }

    @PostMapping("/energy/auditor/verify")
    Map<String,Object> verifyAuditor(@RequestBody Map<String,Object> body,HttpServletResponse response) throws Exception {
        return verify("auditor",body,response);
    }

    @PostMapping("/auth/password/forgot")
    Document forgot(@RequestBody Map<String,Object> body,HttpServletRequest request) { return recover(body,request,false); }

    @PostMapping("/auth/password/resend")
    Document resendPassword(@RequestBody Map<String,Object> body,HttpServletRequest request) { return recover(body,request,true); }
}
