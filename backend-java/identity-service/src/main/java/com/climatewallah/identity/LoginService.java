package com.climatewallah.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.*;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
final class LoginService {
    private final Accounts accounts;
    private final Sessions sessions;
    private final Permissions permissions;

    LoginService(Accounts accounts, Sessions sessions, Permissions permissions) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.permissions = permissions;
    }

    record Login(@NotBlank @Size(max=254) String identifier, @NotBlank @Size(max=72) String password) {}

    void headers(HttpServletResponse resp, HttpServletRequest request) {
        resp.setHeader("Cache-Control", "private, no-store");
        if ("cross-site".equals(request.getHeader("Sec-Fetch-Site"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    Map<String,Object> profile(Document account) {
        Map<String,Object> result = new HashMap<>();
        for (var key : List.of("id","role","name","email","public_id","phone","organization","is_demo",
                "auditor_status","reviewer_status","requires_subscription")) {
            if (account.containsKey(key)) result.put(key, account.get(key));
        }
        if (!"admin".equals(account.get("role"))) {
            result.put("is_demo", Boolean.TRUE.equals(account.get("is_demo")));
            for (var key : List.of("public_id","phone","organization")) result.putIfAbsent(key, null);
        }
        if ("auditor".equals(account.get("role"))) result.putIfAbsent("auditor_status", "pending");
        if ("reviewer".equals(account.get("role"))) {
            result.putIfAbsent("reviewer_status", "approved");
            result.putIfAbsent("requires_subscription", false);
            result.put("subscription", subscription(account));
        }
        if ("admin".equals(account.get("role"))) {
            result.put("login_id", account.getString("login_id"));
            result.put("super_admin", permissions.root(account));
            result.put("delegated", account.getBoolean("delegated", false));
            result.put("permissions", account.get("permissions", new Document()));
        }
        return result;
    }

    /** Plan state as the reviewer pages read it. Payments remains the owner of plan changes. */
    static Document subscription(Document account) {
        var state = new Document("status","active").append("active",true).append("ends_at",null).append("days_remaining",null);
        if (!Boolean.TRUE.equals(account.get("requires_subscription"))) return state.append("grandfathered",true);
        var plan = account.get("subscription") instanceof Document saved ? saved : new Document();
        if (!(plan.get("ends_at") instanceof String ends) || ends.isEmpty()) return state.append("status","not_started").append("active",false);
        try {
            long left = java.time.Duration.between(java.time.Instant.now(), java.time.OffsetDateTime.parse(ends).toInstant()).toMillis();
            boolean active = left > 0 && "active".equals(plan.get("status"));
            return new Document(plan).append("status",active?"active":"expired").append("active",active)
                    .append("days_remaining",Math.max(0,Math.ceilDiv(left,86_400_000L)));
        } catch (java.time.DateTimeException invalid) {
            return state.append("status","expired").append("active",false).append("ends_at",ends).append("days_remaining",0);
        }
    }

    Map<String,Object> authenticate(Login input, HttpServletRequest req, HttpServletResponse resp,
                                    boolean adminOnly) throws Exception {
        if (input.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var account = accounts.login(input.identifier(), input.password(), req.getRemoteAddr(), adminOnly);
        sessions.start(account, resp);
        return profile(account);
    }

}
