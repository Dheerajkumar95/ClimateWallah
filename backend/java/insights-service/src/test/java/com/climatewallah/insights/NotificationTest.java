package com.climatewallah.insights;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class NotificationTest {
    @Test void linkAndFieldsRespectWorkspace() {
        for (String link : new String[]{"//example.org","/portal/../admin","/admin","/portal/%2e%2e/admin","/portalx"})
            assertNull(Notifications.href(link,"client"));
        var view = Notifications.view(new Document("link","/portal/one?q=1").append("private",123),"client");
        assertEquals("/portal/one?q=1",view.get("href"));
        assertEquals("Workspace update",view.get("title"));
        assertFalse(view.containsKey("private"));
    }

    @Test void roleAndDelegationAreChecked() {
        var reviewer = new Notifications.Actor("r","reviewer",false);
        assertThrows(ResponseStatusException.class,()->reviewer.require("client"));
        assertEquals("r",reviewer.require("reviewer","auditor"));
        var limited = new Notifications.Actor("a","admin",true);
        assertThrows(ResponseStatusException.class,()->limited.require("admin"));
    }
}
