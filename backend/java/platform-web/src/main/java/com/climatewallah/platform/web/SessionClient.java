package com.climatewallah.platform.web;

import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.json.JsonMapper;
import static org.springframework.http.HttpStatus.*;

public final class SessionClient {
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String url;

    public enum Target {
        PAYMENTS("payments"), CERTIFICATION("certification"), CREDENTIALS("credentials"), ENERGY("energy"), CONTENT("content"), NOTIFICATIONS("notifications"), OVERVIEW("overview");
        final String path;
        Target(String path) { this.path = path; }
    }

    public SessionClient(int port, Target target) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid local identity port");
        url = "http://127.0.0.1:" + port + "/internal/" + target.path + "/authorize?write=";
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

    private static String reason(String body) {
        var problem = JSON.readTree(body);
        return problem != null && problem.path("detail").isString() ? problem.path("detail").asString() : null;
    }

    public tools.jackson.databind.JsonNode authorize(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        if ("cross-site".equals(request.getHeader("Sec-Fetch-Site"))) throw new ResponseStatusException(FORBIDDEN);
        boolean write = !Set.of("GET","HEAD").contains(request.getMethod());
        String access = cookie(request,"access_token");
        if (access == null || !access.matches("[A-Za-z0-9_.-]{1,4096}")) throw new ResponseStatusException(UNAUTHORIZED);
        // A busy machine may answer late. Ending the wait too early turns a slow page into a failed one.
        var call = HttpRequest.newBuilder(URI.create(url + write)).timeout(Duration.ofSeconds(6))
                .header("Authorization","Bearer " + access)
                .header("X-CW-Method",request.getMethod()).POST(HttpRequest.BodyPublishers.noBody());
        // One id then finds the request in the logs of both services.
        if (org.slf4j.MDC.get("requestId") instanceof String id) call.header("X-Request-Id",id);
        // The matched template decides delegated access, so encoded or ambiguous browser paths cannot.
        if (request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String route)
            call.header("X-CW-Route",route);
        if (write) {
            var csrf = cookie(request,"csrf_token");
            if (csrf == null || !csrf.matches("[A-Za-z0-9_-]{1,128}") || !csrf.equals(request.getHeader("X-CSRF-Token")))
                throw new ResponseStatusException(FORBIDDEN,"Invalid CSRF token");
            call.header("Cookie","csrf_token="+csrf).header("X-CSRF-Token",csrf);
        }
        try {
            var result = http.send(call.build(), HttpResponse.BodyHandlers.ofString());
            if (result.statusCode()==401) throw new ResponseStatusException(UNAUTHORIZED);
            if (result.statusCode()==403) throw new ResponseStatusException(FORBIDDEN,reason(result.body()));
            if (result.statusCode()!=200) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            var data = JSON.readTree(result.body());
            if (data == null || !data.isObject()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            return data;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        } catch (IOException | tools.jackson.core.JacksonException failure) {
            io.micrometer.core.instrument.Metrics.counter("cw.identity.unreachable").increment();
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
    }
}
