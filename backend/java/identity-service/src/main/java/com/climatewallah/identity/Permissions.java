package com.climatewallah.identity;

import java.util.*;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class Permissions {
    enum Domain { CERTIFICATION, ENERGY }
    enum Action { READ, EDIT, DOWNLOAD, UPLOAD, MANAGE_TEAM, SUBMIT }
    record Resource(Domain domain, String project, String section, String document) {}
    record Grant(String user, String role, Resource scope, Set<Action> actions, boolean accepted, boolean blocked) {}

    private final String rootId,bootstrapLogin;

    Permissions(String rootId) { this(rootId,""); }

    /** A configured identity always wins. The bootstrap login only applies when no identity is configured. */
    @Autowired
    Permissions(@Value("${cw.identity.root:${SUPER_ADMIN_ID:}}") String rootId,
                @Value("${cw.identity.root-login:${ADMIN_LOGIN_ID:admin}}") String bootstrapLogin) {
        this.rootId = rootId;
        this.bootstrapLogin = bootstrapLogin;
    }

    boolean root(Document a) {
        if (!"admin".equals(a.get("role")) || AdminGrants.delegated(a) || !a.getBoolean("active", true)) return false;
        return rootId.isBlank() ? !bootstrapLogin.isBlank() && bootstrapLogin.equals(a.get("login_id"))
                : rootId.equals(a.get("id"));
    }

    boolean admin(Document a, String module, String action, boolean write) {
        if (!"admin".equals(a.get("role")) || !a.getBoolean("active", true)
                || !Set.of("certification","energy","billing","people","audit","checklists").contains(module)) return false;
        if (root(a)) return true;
        if (a.getList("blocked_actions", String.class, List.of()).contains(action)) return false;
        String level = a.get("permissions", new Document()).getString(module);
        return "manage".equals(level) || (!write && "view".equals(level));
    }

    // Resource ownership, assignment and grants must be loaded by the owning domain on each request.
    boolean allowed(Document a, Resource resource, String owner, String assigned, boolean editEnabled,
                    Collection<Grant> grants, Action action) {
        String id = a.getString("id");
        String role = a.getString("role");
        if (id == null || id.isBlank() || !a.getBoolean("active", true) || resource.domain() == null
                || resource.project() == null || resource.project().isBlank() || action == null) return false;
        if ("client".equals(role) && id.equals(owner)) return true;
        String professional = resource.domain() == Domain.CERTIFICATION ? "reviewer" : "auditor";
        if (professional.equals(role)) {
            return id.equals(assigned) && (action == Action.READ || action == Action.DOWNLOAD
                    || (editEnabled && (action == Action.EDIT || action == Action.UPLOAD)));
        }
        if (!"client".equals(role)) return false;
        return grants.stream().anyMatch(g -> g.accepted() && !g.blocked() && id.equals(g.user())
                && role.equals(g.role()) && g.scope().domain() == resource.domain()
                && resource.project().equals(g.scope().project())
                && (g.scope().section() == null || g.scope().section().equals(resource.section()))
                && (g.scope().document() == null || g.scope().document().equals(resource.document()))
                && g.actions().contains(action));
    }
}
