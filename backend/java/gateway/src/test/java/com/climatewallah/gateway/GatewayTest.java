package com.climatewallah.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s")
class GatewayTest {
    private static final AtomicInteger unexpected = new AtomicInteger();
    private static final HttpServer cert = upstream(true);
    private static final HttpServer legacy = upstream(false);
    private static final JsonMapper json = new JsonMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    @LocalServerPort int port;

    private static HttpServer upstream(boolean certification) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", ex -> {
                try (ex) {
                    var path = ex.getRequestURI().getPath();
                    var headers = ex.getRequestHeaders();
                    if ((certification && !path.equals("/api/health")) ||
                            (!certification && !path.startsWith("/api/public/")) ||
                            !ex.getRequestMethod().equals("GET")) {
                        unexpected.incrementAndGet();
                        ex.sendResponseHeaders(418, -1);
                        return;
                    }
                    if (path.endsWith("/about")) {
                        try {
                            Thread.sleep(2500);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    boolean leaked = headers.containsKey("Cookie") || headers.containsKey("Authorization")
                            || headers.containsKey("X-User-Role");
                    byte[] body = (path + "|" + headers.getFirst("X-Request-Id") + "|" + leaked)
                            .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("X-Request-Id", "other-id");
                    ex.getResponseHeaders().add("Set-Cookie", "private=value");
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry properties) {
        properties.add("cw.edge.certification", () -> "http://127.0.0.1:" + cert.getAddress().getPort());
        properties.add("cw.edge.legacy", () -> "http://127.0.0.1:" + legacy.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        cert.stop(0);
        legacy.stop(0);
        assertEquals(0, unexpected.get());
    }

    private HttpResponse<String> call(String path, String id, String method) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(8)).method(method, HttpRequest.BodyPublishers.noBody())
                .header("Cookie", "test=private").header("Authorization", "Bearer dummy")
                .header("X-User-Role", "admin").header("X-Request-Id", id).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void preservesRequestIdAndIsolatesCredentials() throws Exception {
        for (var path : new String[]{"/api/health", "/api/public/services"}) {
            var r = call(path, "cw-42", "GET");
            assertEquals(200, r.statusCode(), r.body());
            assertEquals(path + "|cw-42|false", r.body());
            assertEquals(java.util.List.of("cw-42"), r.headers().allValues("X-Request-Id"));
            assertTrue(r.headers().allValues("Set-Cookie").isEmpty());
        }
    }

    @Test
    void replacesInvalidCorrelationId() throws Exception {
        var r = call("/api/health", "invalid id", "GET");
        var id = r.headers().firstValue("X-Request-Id").orElseThrow();
        UUID.fromString(id);
        assertEquals("/api/health|" + id + "|false", r.body());
    }

    @Test
    void deniesUnregisteredPathsAndMethods() throws Exception {
        for (String path : new String[]{"/api/admin", "/api/public/services/extra", "/api/payments",
                "/api/health;extra", "/actuator/env"}) {
            assertEquals(404, call(path, "cw-42", "GET").statusCode(), path);
        }
        assertEquals(404, call("/api/health", "cw-42", "POST").statusCode());
    }

    @Test
    void slowLegacyResponseReturnsSafeTimeout() throws Exception {
        var r = call("/api/public/about", "slow-test", "GET");
        assertEquals(504, r.statusCode(), r.body());
        var error = json.readTree(r.body());
        assertEquals("GATEWAY_TIMEOUT", error.get("code").asString());
        assertEquals("slow-test", error.get("traceId").asString());
        assertFalse(r.body().contains("127.0.0.1"));
    }

    @Test
    void onlyAcceptsPlainServiceOrigins() {
        for (String uri : new String[]{"file:///tmp", "http://user:pass@host", "http://host/api",
                "https://host?query", "http://host#part", "http://host:65536"}) {
            assertThrows(IllegalArgumentException.class, () -> new EdgeRoutes.Origins(URI.create(uri), null, null));
        }
    }

    @Test void catalogPathsAreExplicit() {
        for (String suffix : new String[]{"services", "projects", "industries/cement", "blogs/green-1"})
            assertTrue(EdgeRoutes.allowedCatalogPath("/api/public/" + suffix));
        for (String suffix : new String[]{"settings", "team", "projects/", "about/x", "blogs/a/b", "services/.."})
            assertFalse(EdgeRoutes.allowedCatalogPath("/api/public/" + suffix));
    }

}
