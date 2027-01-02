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
        var data=client.authorize(request,response);
        var email=data.path("email");
        if (data.path("preferences").isObject()) request.setAttribute("preferences",data.path("preferences"));
        if (!email.isString() || email.asString().isBlank()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        return email.asString();
    }
}
