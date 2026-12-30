package com.climatewallah.catalog;

import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("content-preview & rehearsal")
final class ContentGuard {
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String url;

    ContentGuard(@Value("${cw.catalog.identity-port:18081}") int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid local identity port");
        url = "http://127.0.0.1:" + port + "/internal/content/authorize?write=";
    }

    private static String cookie(HttpServletRequest request, String name) {
        String value = null;
        if (request.getCookies() != null) for (var cookie : request.getCookies()) {
            if (!name.equals(cookie.getName())) continue;
            if (value != null) throw new ResponseStatusException(BAD_REQUEST);
            value = cookie.getValue();
        }
        return value;
    }

    String authorize(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        if ("cross-site".equals(request.getHeader("Sec-Fetch-Site"))) throw new ResponseStatusException(FORBIDDEN);
        boolean write = !Set.of("GET","HEAD").contains(request.getMethod());
        String access = cookie(request,"access_token");
        if (access == null || !access.matches("[A-Za-z0-9_.-]{1,4096}")) throw new ResponseStatusException(UNAUTHORIZED);
        var call = HttpRequest.newBuilder(URI.create(url + write)).timeout(Duration.ofSeconds(3))
                .header("Authorization","Bearer " + access).POST(HttpRequest.BodyPublishers.noBody());
        if (write) {
            var csrf = cookie(request,"csrf_token");
            if (csrf == null || !csrf.matches("[A-Za-z0-9_-]{1,128}") || !csrf.equals(request.getHeader("X-CSRF-Token")))
                throw new ResponseStatusException(FORBIDDEN);
            call.header("Cookie","csrf_token="+csrf).header("X-CSRF-Token",csrf);
        }
        try {
            var result = http.send(call.build(), HttpResponse.BodyHandlers.ofString());
            if (result.statusCode()==401) throw new ResponseStatusException(UNAUTHORIZED);
            if (result.statusCode()==403) throw new ResponseStatusException(FORBIDDEN);
            if (result.statusCode()!=200) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            var email = JSON.readTree(result.body()).path("email");
            if (!email.isString() || email.asString().isBlank()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            return email.asString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
    }
}
