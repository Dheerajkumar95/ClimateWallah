package com.climatewallah.identity;

import jakarta.servlet.http.*;
import java.util.*;
import org.bson.Document;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.FORBIDDEN;

@RestController
final class EnergyAccess {
    private final Accounts accounts;
    private final Sessions sessions;

    EnergyAccess(Accounts accounts,Sessions sessions) {
        this.accounts=accounts;
        this.sessions=sessions;
    }

    @PostMapping("/internal/energy/authorize")
    Document authorize(@RequestParam boolean write,HttpServletRequest req,HttpServletResponse resp) {
        resp.setHeader("Cache-Control","private, no-store");
        var session=sessions.access(req);
        var account=accounts.current(session);
        if (write) Sessions.check(session,req);
        String role=account.getString("role");
        boolean waiting="auditor".equals(role) && !"approved".equals(account.get("auditor_status"));
        // Energy opens only the empty portfolio for this state. Every write stays closed here.
        if (!Set.of("client","admin","auditor").contains(role) || write && waiting) throw new ResponseStatusException(FORBIDDEN);
        AdminGrants.relayed(account,req,write);
        var actor=AdminGrants.view(account).append("id",account.getString("id")).append("role",role)
                .append("name",Objects.toString(account.get("name"),""));
        if (waiting) actor.append("awaiting_approval",true);
        String email=Objects.toString(account.get("email"),"").strip().toLowerCase(Locale.ROOT);
        if (Boolean.TRUE.equals(account.get("is_demo")) || email.matches("(client|auditor|reviewer)[1-3]@gmail[.]com"))
            actor.append("demo_batch_id",Objects.toString(account.get("demo_batch_id"),"climatewallah-showcase-v04"));
        return actor;
    }

    @PostMapping("/internal/credentials/authorize")
    Document credentials(@RequestParam boolean write,HttpServletRequest req,HttpServletResponse resp) {
        resp.setHeader("Cache-Control","private, no-store");
        var session=sessions.access(req);
        var account=accounts.current(session);
        if (write) Sessions.check(session,req);
        String role=account.getString("role");
        if (!Set.of("admin","auditor").contains(role)) throw new ResponseStatusException(FORBIDDEN);
        AdminGrants.relayed(account,req,write);
        var result=AdminGrants.view(account).append("role",role).append("id",account.getString("id"));
        for (var field : List.of("auditor_status","credential","email_verified","is_demo","demo_batch_id"))
            if (account.containsKey(field)) result.put(field,account.get(field));
        return result;
    }

    @PostMapping("/internal/payments/authorize")
    Document payments(@RequestParam boolean write,HttpServletRequest req,HttpServletResponse resp) {
        resp.setHeader("Cache-Control","private, no-store");
        var session=sessions.access(req);
        var account=accounts.current(session);
        if(write)Sessions.check(session,req);
        String role=account.getString("role");
        if(!Set.of("admin","client","auditor","reviewer").contains(role))throw new ResponseStatusException(FORBIDDEN);
        AdminGrants.relayed(account,req,write);
        return AdminGrants.view(account).append("id",account.getString("id")).append("role",role)
                .append("is_demo",Boolean.TRUE.equals(account.get("is_demo"))||account.get("demo_batch_id")!=null||
                        account.get("email","").matches("(client|auditor|reviewer)[1-3]@gmail[.]com"));
    }
}
