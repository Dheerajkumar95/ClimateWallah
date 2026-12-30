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
        if ("admin".equals(account.get("role"))) {
            result.put("login_id", account.getString("login_id"));
            result.put("super_admin", permissions.root(account));
            result.put("delegated", account.getBoolean("delegated", false));
            result.put("permissions", account.get("permissions", new Document()));
        }
        return result;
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
