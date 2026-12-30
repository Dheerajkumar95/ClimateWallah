package com.climatewallah.identity;

import com.mongodb.client.*;
import com.mongodb.client.model.*;
import jakarta.servlet.http.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.Document;
import org.bson.types.Binary;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/workspace")
final class WorkspaceProfile {
    private static final Map<String,Integer> FIELDS = Map.of("name",150,"phone",30,"organization",180,
            "designation",120,"city",100,"address",500,"bio",1000);
    private final MongoDatabase db;
    private final Accounts accounts;
    private final Sessions sessions;
    private final LoginService shared;

    WorkspaceProfile(MongoDatabase db,Accounts accounts,Sessions sessions,LoginService shared) {
        this.db=db;
        this.accounts=accounts;
        this.sessions=sessions;
        this.shared=shared;
    }

    @ModelAttribute
    void authorize(HttpServletRequest request,HttpServletResponse response) {
        shared.headers(response,request);
        var session = sessions.access(request);
        if (!Set.of("GET","HEAD").contains(request.getMethod())) Sessions.check(session,request);
        request.setAttribute("account",accounts.current(session));
    }

    static Document validate(Map<String,Object> body) {
        var result = new Document();
        for (var entry : body.entrySet()) {
            var key = entry.getKey();
            if (!FIELDS.containsKey(key) || !(entry.getValue() instanceof String raw))
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            var value = raw.strip();
            int length = value.codePointCount(0,value.length());
            if (length>FIELDS.get(key) || value.indexOf(0)>=0 || ("name".equals(key) && length<2)
                    || ("phone".equals(key) && length>0 && !value.matches("[+0-9() .-]{6,30}")))
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            result.put(key,value);
        }
        return result;
    }

    static Document view(Document user) {
        var out = new Document();
        FIELDS.keySet().forEach(key -> out.put(key,Objects.toString(user.get(key),"")));
        if (out.getString("organization").isEmpty()) out.put("organization",Objects.toString(user.get("company"),""));
        for (String key : List.of("id","role","email","public_id")) out.put(key,user.get(key));
        for (String key : List.of("is_demo","email_verified")) out.put(key,Boolean.TRUE.equals(user.get(key)));
        Object created = user.get("created_at");
        out.put("created_at",created instanceof Date d ? d.toInstant().toString() : created);
        String state = Objects.toString(user.get("auditor_status"),"");
        if (state.isBlank()) state = Objects.toString(user.get("reviewer_status"),"");
        out.put("account_status",state.isBlank() ? "active" : state);
        String version = Objects.toString(user.get("avatar_version"),"");
        out.put("avatar_url",version.isBlank() ? null : "/api/workspace/profile/avatar?version="
                + URLEncoder.encode(version,StandardCharsets.UTF_8).replace("+","%20"));
        return out;
    }

    @GetMapping("/profile")
    Document get(@RequestAttribute("account") Document user) { return view(user); }

    @PutMapping("/profile")
    Document update(@RequestAttribute("account") Document user,@RequestBody Map<String,Object> body) {
        Document changes = validate(body);
        if (changes.isEmpty()) return view(user);
        changes.put("profile_updated_at",Instant.now().toString());
        String role = user.getString("role");
        var updated = db.getCollection("admin".equals(role) ? "admins" : "users")
                .findOneAndUpdate(and(eq("_id",user.get("_id")),eq("password_hash",user.get("password_hash"))),
                        new Document("$set",changes),new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        if (updated==null) throw new ResponseStatusException(CONFLICT);
        return view(updated.append("role",role));
    }

    @GetMapping(value="/profile/avatar",produces="image/png")
    byte[] avatar(@RequestAttribute("account") Document user,HttpServletResponse response) {
        var image = db.getCollection("profile_avatars").find(and(eq("user_id",user.get("id")),eq("role",user.get("role"))))
                .projection(new Document("data",1)).first();
        if (image==null || !(image.get("data") instanceof Binary data)) throw new ResponseStatusException(NOT_FOUND);
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Content-Disposition","inline; filename=\"profile-photo.png\"");
        return data.getData();
    }
}
