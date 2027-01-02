package com.climatewallah.identity;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.bson.Document;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

/**
 * Module-level delegation, ported from backend/python/app/services/access.py.
 * Decisions use the matched route template supplied by the owning service, never a raw browser path.
 */
@Component
final class AdminGrants {
    static final String METHOD="X-CW-Method",ROUTE="X-CW-Route";
    static final List<String> MODULES=List.of("energy","certification","checklists","billing","people","audit");
    static final Map<String,String> ACTIONS;
    static {
        var actions=new LinkedHashMap<String,String>();
        actions.put("assign","certification");
        actions.put("finalize","certification");
        actions.put("awards","certification");
        actions.put("publish","checklists");
        actions.put("payouts","billing");
        actions.put("gateway","billing");
        actions.put("credentials","people");
        actions.put("assign_audits","energy");
        ACTIONS=Collections.unmodifiableMap(actions);
    }
    static final String DENIED="This action is outside your assigned permissions.";
    private static final Set<String> SELF=Set.of("/api/auth/me","/api/auth/csrf","/api/admin/auth/me",
            "/api/admin/auth/logout","/api/admin/auth/change-password");
    // No legacy counterpart exists for these financial writes, so no grant can cover them.
    private static final Set<String> ROOT_ONLY=Set.of("/api/admin/portal/transactions/{id}/refund",
            "/api/admin/portal/transactions/{id}/cancel");

    /** Anything except an explicit false or an absent flag counts as delegated. */
    static boolean delegated(Document account) {
        return !Boolean.FALSE.equals(account.getOrDefault("delegated",false));
    }

    static Document permissions(Document account) {
        return account.get("permissions") instanceof Document grants?grants:new Document();
    }

    static boolean blocked(Document account,String action) {
        return account.get("blocked_actions") instanceof List<?> list && list.contains(action);
    }

    static boolean allowed(Document account,String module) {
        return !delegated(account) || Set.of("view","manage").contains(Objects.toString(permissions(account).get(module),""));
    }

    static String action(String path) {
        var parts=path.split("/");
        String last=parts[parts.length-1];
        if (path.startsWith("/api/collaboration/") && List.of(parts).contains("award")) return "awards";
        if (path.startsWith("/api/energy/") && Set.of("assign","unassign").contains(last)) return "assign_audits";
        if (!path.startsWith("/api/admin/portal/")) return null;
        if (parts[4].equals("assign") || last.equals("unassign")) return "assign";
        if (last.equals("finalize")) return "finalize";
        if (last.equals("publish")) return "publish";
        if (parts[4].startsWith("payout")) return "payouts";
        if (parts[4].equals("payment-settings")) return "gateway";
        return last.equals("password")?"credentials":null;
    }

    static String module(String path) {
        if (path.startsWith("/api/energy/")) return "energy";
        for (String prefix:List.of("/api/collaboration/","/api/uploads/evidence/","/api/uploads/certificates/"))
            if (path.startsWith(prefix)) return "certification";
        if (!path.startsWith("/api/admin/portal/")) return null;
        String part=path.split("/")[4];
        if (starts(part,"billing","payout","payment","transaction","razorpay","qr-","earning","plan")) return "billing";
        if (starts(part,"checklist","certification-types")) return "checklists";
        if (starts(part,"reviewer","client","professional")) return "people";
        if (starts(part,"audit")) return "audit";
        return Set.of("projects","assign","certification-projects").contains(part)?"certification":null;
    }

    private static boolean starts(String value,String... prefixes) {
        return Arrays.stream(prefixes).anyMatch(value::startsWith);
    }

    static void enforce(Document account,String method,String path) {
        if (!"admin".equals(account.get("role")) || !delegated(account)) return;
        // The overview scopes each metric separately. Its write only affects the signed-in account.
        if (path.equals("/api/admin/overview") && method.equals("GET")
                || path.equals("/api/admin/overview/cards") && method.equals("PUT")) return;
        if (SELF.contains(path) || starts(path,"/api/workspace/profile","/api/workspace/notifications","/api/checklist-guides/")) return;
        boolean read=Set.of("GET","HEAD").contains(method);
        String action=read?null:action(path);
        if (action!=null && blocked(account,action))
            throw new ResponseStatusException(FORBIDDEN,"This operation is restricted by the Super Admin.");
        String module=module(path);
        Object level=module==null?null:permissions(account).get(module);
        if (!("manage".equals(level) || read && "view".equals(level)) || ROOT_ONLY.contains(path))
            throw new ResponseStatusException(FORBIDDEN,DENIED);
    }

    /** Applies the policy to a call relayed by another service. Missing or inconsistent route data is refused. */
    static void relayed(Document account,HttpServletRequest request,boolean write) {
        if (!"admin".equals(account.get("role")) || !delegated(account)) return;
        String method=request.getHeader(METHOD),route=request.getHeader(ROUTE);
        if (method==null || route==null || !method.matches("[A-Z]{3,7}") || !route.matches("/api/[A-Za-z0-9_{}/.-]{1,250}")
                || route.endsWith("/") || route.contains("//") || write==Set.of("GET","HEAD").contains(method))
            throw new ResponseStatusException(FORBIDDEN);
        enforce(account,method,route);
    }

    /** Fields a domain service needs for its own delegated checks. */
    static Document view(Document account) {
        var result=new Document("delegated",delegated(account));
        if (delegated(account)) result.append("permissions",permissions(account))
                .append("blocked_actions",account.get("blocked_actions") instanceof List<?> list?list:List.of());
        return result;
    }
}
