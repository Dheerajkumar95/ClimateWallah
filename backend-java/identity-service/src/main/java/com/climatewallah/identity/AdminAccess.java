package com.climatewallah.identity;

import com.mongodb.MongoWriteException;
import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

/** Delegated administrator accounts. Only the bootstrap Super Admin can read or change them. */
@RestController
@RequestMapping("/api/access")
final class AdminAccess {
    private final MongoDatabase db;
    private final MongoCollection<Document> admins;
    private final Accounts accounts;
    private final Sessions sessions;
    private final Permissions permissions;
    private final LoginService shared;
    private final Clock clock;
    private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder(12);

    AdminAccess(MongoDatabase db,Accounts accounts,Sessions sessions,Permissions permissions,LoginService shared,Clock clock) {
        this.db=db;
        this.accounts=accounts;
        this.sessions=sessions;
        this.permissions=permissions;
        this.shared=shared;
        this.clock=clock;
        admins=db.getCollection("admins");
        admins.createIndex(new Document("id",1));
        for (String field:List.of("login_id","email"))
            com.climatewallah.platform.web.Indexes.unique(admins,new Document(field,1),gt(field,""));
    }

    record Grants(Document permissions,boolean active,List<String> blocked) {
        Document fields() {
            return new Document("permissions",permissions).append("active",active).append("blocked_actions",blocked);
        }
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        shared.headers(response,request);
        var session=sessions.access(request);
        var account=accounts.current(session);
        if (!permissions.root(account)) throw new ResponseStatusException(FORBIDDEN,"Super Admin access required.");
        if (!Set.of("GET","HEAD").contains(request.getMethod())) Sessions.check(session,request);
        request.setAttribute("account",account);
    }

    private static void check(boolean valid,HttpStatus status,String detail) {
        if (!valid) throw new ResponseStatusException(status,detail);
    }

    static Grants grants(Map<String,Object> body) {
        var levels=new Document();
        check(body.get("permissions") instanceof Map<?,?>,UNPROCESSABLE_ENTITY,"Invalid permission.");
        ((Map<?,?>)body.get("permissions")).forEach((key,level)->{
            check(key instanceof String && AdminGrants.MODULES.contains(key)
                    && ("view".equals(level) || "manage".equals(level)),UNPROCESSABLE_ENTITY,"Invalid permission.");
            levels.put((String)key,level);
        });
        check(body.getOrDefault("active",true) instanceof Boolean,UNPROCESSABLE_ENTITY,"Invalid account state.");
        check(body.getOrDefault("blocked_actions",List.of()) instanceof List<?> list && list.size()<=32
                && list.stream().allMatch(item->item instanceof String && AdminGrants.ACTIONS.containsKey(item)),
                UNPROCESSABLE_ENTITY,"Unknown restriction.");
        var blocked=((List<?>)body.getOrDefault("blocked_actions",List.of())).stream().map(String.class::cast).toList();
        return new Grants(levels,(Boolean)body.getOrDefault("active",true),blocked);
    }

    private Document entry(Document actor,Grants grants) {
        return new Document("at",clock.instant().toString()).append("by",actor.getString("id"))
                .append("permissions",grants.permissions()).append("blocked_actions",grants.blocked()).append("active",grants.active());
    }

    private static int length(String value) { return value.codePointCount(0,value.length()); }

    @GetMapping("/admins")
    Map<String,Object> list() {
        var rows=admins.find(eq("delegated",true)).projection(Projections.fields(Projections.excludeId(),
                Projections.include("name","id","email","active","permissions","blocked_actions"))).limit(500).into(new ArrayList<>());
        var result=new LinkedHashMap<String,Object>();
        result.put("actions",AdminGrants.ACTIONS);
        result.put("modules",AdminGrants.MODULES);
        result.put("accounts",rows);
        return result;
    }

    @PostMapping("/admins")
    Map<String,String> create(@RequestAttribute("account") Document actor,@RequestBody Map<String,Object> body) {
        var grants=grants(body);
        check(body.get("name") instanceof String name && length(name)>=2 && length(name)<=100 && !name.isBlank()
                && name.indexOf(0)<0 && body.get("password") instanceof String secret && length(secret)>=12 && length(secret)<=64
                && secret.getBytes(StandardCharsets.UTF_8).length<=72,UNPROCESSABLE_ENTITY,"Check name and password length.");
        String email=Enrollment.email(body),name=((String)body.get("name")).strip();
        // Cheap rejection before hashing. The indexes and the second user lookup settle concurrent requests.
        check(!registered(email) && admins.countDocuments(or(eq("email",email),eq("login_id",email)))==0,
                CONFLICT,"Email is already registered.");
        String key=UUID.randomUUID().toString().replace("-","");
        var history=entry(actor,grants);
        try {
            admins.insertOne(new Document("id",key).append("name",name).append("email",email).append("login_id",email)
                    .append("password_hash",encoder.encode((String)body.get("password"))).append("delegated",true)
                    .append("permissions",grants.permissions()).append("blocked_actions",grants.blocked())
                    .append("created_by",actor.getString("id")).append("created_at",history.get("at"))
                    .append("active",grants.active()).append("grant_history",List.of(history)));
        } catch (MongoWriteException error) {
            if (error.getCode()==11000) throw new ResponseStatusException(CONFLICT,"Account already exists.");
            throw error;
        }
        if (registered(email)) {
            admins.deleteOne(eq("id",key));
            throw new ResponseStatusException(CONFLICT,"Email is already registered.");
        }
        return Map.of("id",key);
    }

    private boolean registered(String email) {
        return db.getCollection("users").find(eq("email",email)).projection(Projections.include("_id")).first()!=null;
    }

    @PutMapping("/admins/{key}")
    Map<String,Boolean> change(@RequestAttribute("account") Document actor,@PathVariable String key,
                               @RequestBody Map<String,Object> body) {
        var grants=grants(body);
        var result=admins.updateOne(and(eq("id",key),eq("delegated",true)),
                new Document("$set",grants.fields()).append("$push",new Document("grant_history",entry(actor,grants))));
        check(result.getMatchedCount()==1,NOT_FOUND,"Delegated account not found.");
        if (!grants.active()) db.getCollection("auth_sessions").deleteMany(and(eq("uid",key),eq("role","admin")));
        return Map.of("saved",true);
    }

    @GetMapping("/admins/{key}/history")
    List<?> history(@PathVariable String key) {
        var record=admins.find(and(eq("id",key),eq("delegated",true)))
                .projection(Projections.fields(Projections.excludeId(),Projections.slice("grant_history",-50),
                        Projections.include("id"))).first();
        check(record!=null,NOT_FOUND,"Account unavailable.");
        var rows=new ArrayList<Object>(record.get("grant_history") instanceof List<?> list?list:List.of());
        Collections.reverse(rows);
        return rows;
    }
}
