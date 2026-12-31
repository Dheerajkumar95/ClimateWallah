package com.climatewallah.identity;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/** Replays decisions recorded from the legacy policy by backend-java/access_fixtures.py. */
class AdminGrantsTest {
    private static Document fixture() throws Exception {
        try (var file=AdminGrantsTest.class.getResourceAsStream("/access-rules.json")) {
            return Document.parse(new String(file.readAllBytes(),StandardCharsets.UTF_8));
        }
    }

    private static boolean allowed(Document account,String operation) {
        var parts=operation.split(" ");
        try {
            AdminGrants.enforce(account,parts[0],parts[1]);
            return true;
        } catch (ResponseStatusException denied) {
            assertEquals(403,denied.getStatusCode().value());
            return false;
        }
    }

    private static Document delegated(Object grants) {
        return new Document((Document)grants).append("role","admin").append("delegated",true);
    }

    @Test void everyLegacyOperationKeepsItsDelegatedDecision() throws Exception {
        var data=fixture();
        assertEquals(AdminGrants.MODULES,data.getList("modules",String.class));
        assertEquals(new ArrayList<>(AdminGrants.ACTIONS.entrySet()),
                new ArrayList<>(new LinkedHashMap<>(data.get("actions",Document.class)).entrySet()));
        var accounts=data.get("accounts",Document.class);
        var rules=data.get("allowed",Document.class);
        assertEquals(382,rules.size());
        for (var rule:rules.entrySet()) for (var account:accounts.entrySet())
            assertEquals(((List<?>)rule.getValue()).contains(account.getKey()),
                    allowed(delegated(account.getValue()),rule.getKey()),rule.getKey()+" as "+account.getKey());
    }

    @Test void accountManagementAndNewFinancialWritesStayWithRoot() throws Exception {
        var manager=delegated(fixture().get("accounts",Document.class).get("manage"));
        for (String operation:List.of("GET /api/access/admins","POST /api/access/admins","GET /api/admin/blog_posts",
                "PUT /api/workspace/dashboard/preferences","POST /api/admin/portal/transactions/{id}/refund",
                "POST /api/admin/portal/transactions/{id}/cancel","GET /api/admin/portal/unknown","GET /internal/energy/months"))
            assertFalse(allowed(manager,operation),operation);
        manager.put("delegated","unexpected");
        assertFalse(allowed(manager,"GET /api/access/admins"));
        assertTrue(allowed(new Document("role","admin"),"POST /api/access/admins"));
    }
}
