package com.climatewallah.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Local introspection for website administration. Never registered on the public edge. */
@RestController
final class ContentAccess {
    private final Accounts accounts;
    private final Sessions sessions;

    ContentAccess(Accounts accounts, Sessions sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    @PostMapping("/internal/content/authorize")
    Map<String,Object> authorize(@RequestParam boolean write, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var session = sessions.access(request);
        var account = accounts.current(session);
        // The existing API treats a non-administrator session as unauthenticated on website administration routes.
        if (!"admin".equals(account.get("role"))) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Session expired");
        if (!Boolean.FALSE.equals(account.getOrDefault("delegated",false))
                || !(account.get("email") instanceof String email) || email.isBlank())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,AdminGrants.DENIED);
        if (write) Sessions.check(session, request);
        var result=new java.util.HashMap<String,Object>();
        result.put("email",email);
        if (account.get("dashboard_preferences") instanceof org.bson.Document prefs) {
            try { result.put("preferences",WorkspaceProfile.preferences("admin",prefs)); }
            catch (ResponseStatusException invalid) {
                result.put("preferences",WorkspaceProfile.preferences("admin",Map.of()));
            }
        }
        return result;
    }

    @PostMapping("/internal/notifications/authorize")
    Map<String,Object> notifications(@RequestParam boolean write, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var session = sessions.access(request);
        var account = accounts.current(session);
        if (write) Sessions.check(session,request);
        return Map.of("id",account.getString("id"),"role",account.getString("role"),
                "delegated",!Boolean.FALSE.equals(account.getOrDefault("delegated",false)));
    }

    /** Metric scopes and stored card choices for the signed-in administrator. */
    @PostMapping("/internal/overview/authorize")
    Map<String,Object> overview(@RequestParam boolean write,HttpServletRequest request,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var session=sessions.access(request);
        var admin=accounts.current(session);
        if (!"admin".equals(admin.get("role"))) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (write) Sessions.check(session,request);
        AdminGrants.relayed(admin,request,write);
        return Map.of("id",admin.getString("id"),
                "modules",AdminGrants.MODULES.stream().filter(module->AdminGrants.allowed(admin,module)).toList(),
                "cards",admin.get("overview_cards") instanceof java.util.List<?> cards?cards:java.util.List.of());
    }

    @PostMapping("/internal/certification/authorize")
    Map<String,Object> certification(@RequestParam boolean write,HttpServletRequest request,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var session=sessions.access(request);
        var user=accounts.current(session);
        if (write) Sessions.check(session,request);
        String role=user.getString("role");
        if (!java.util.Set.of("admin","client","reviewer").contains(role)
                || ("reviewer".equals(role) && !"approved".equals(user.getOrDefault("reviewer_status","approved"))))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        AdminGrants.relayed(user,request,write);
        return AdminGrants.view(user).append("id",user.getString("id")).append("role",role)
                .append("name",java.util.Objects.toString(user.get("name"),role))
                .append("batch",Boolean.TRUE.equals(user.get("is_demo"))?java.util.Objects.toString(user.get("demo_batch_id"),"climatewallah-showcase-v04"):"");
    }
}
