package com.climatewallah.catalog;

import com.climatewallah.platform.web.SessionClient;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@Component
@Profile("content-preview & rehearsal")
final class ContentGuard {
    private final SessionClient client;

    ContentGuard(@Value("${cw.catalog.identity-port:18081}") int port) {
        client = new SessionClient(port,SessionClient.Target.CONTENT);
    }

    String authorize(HttpServletRequest request, HttpServletResponse response) {
        var email = client.authorize(request,response).path("email");
        if (!email.isString() || email.asString().isBlank()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        return email.asString();
    }
}
