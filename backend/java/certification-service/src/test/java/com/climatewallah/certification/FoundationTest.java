package com.climatewallah.certification;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(FoundationTest.TestEndpoint.class)
class FoundationTest {
    @LocalServerPort int port;
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @RestController
    static class TestEndpoint {
        record Input(@NotBlank String name) {}
        @PostMapping("/test-only")
        void handle(@Valid @RequestBody Input input) {
            throw new IllegalStateException("private diagnostic");
        }
    }

    private HttpResponse<String> call(String path, String body) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (body != null) {
            req.header("Content-Type", "application/json").header("X-Request-Id", "cw-07")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return client.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void legacyHealthContractAndGeneratedRequestId() throws Exception {
        var res = call("/api/health", null);
        assertEquals(200, res.statusCode());
        var data = json.readTree(res.body());
        assertEquals(2, data.size());
        assertEquals("ok", data.get("status").asString());
        Instant.parse(data.get("time").asString());
        UUID.fromString(res.headers().firstValue("X-Request-Id").orElseThrow());
    }

    @Test
    void readinessAndLivenessAreAvailableWithoutDetails() throws Exception {
        for (String path : new String[]{"liveness", "readiness"}) {
            var res = call("/actuator/health/" + path, null);
            assertEquals(200, res.statusCode());
            assertEquals(json.readTree("{\"status\":\"UP\"}"), json.readTree(res.body()));
        }
    }

    @Test
    void managementConfigurationIsNotExposed() throws Exception {
        assertEquals(404, call("/actuator/env", null).statusCode());
        assertEquals(404, call("/actuator/beans", null).statusCode());
    }

    @Test
    void validationReturnsOnlySafeFieldMessages() throws Exception {
        var res = call("/test-only", "{\"name\":\"\"}");
        assertEquals(422, res.statusCode());
        var data = json.readTree(res.body());
        assertEquals("RULE_FAILED", data.get("code").asString());
        assertEquals("Invalid value", data.get("fields").get("name").asString());
        assertEquals("cw-07", data.get("traceId").asString());
        assertEquals("cw-07", res.headers().firstValue("X-Request-Id").orElseThrow());
    }

    @Test
    void malformedRequestIsNotEchoed() throws Exception {
        var res = call("/test-only", "private-input");
        // The FastAPI baseline returns 422 with detail and request_id for an unreadable body.
        assertEquals(422, res.statusCode());
        assertFalse(res.body().contains("private-input"));
        var data = json.readTree(res.body());
        assertTrue(data.hasNonNull("detail"));
        assertEquals(data.get("traceId").asString(), data.get("request_id").asString());
    }

    @Test
    void unexpectedFailureHidesDiagnostics() throws Exception {
        var res = call("/test-only", "{\"name\":\"sample\"}");
        assertEquals(500, res.statusCode());
        assertFalse(res.body().contains("private diagnostic"));
        assertEquals("INTERNAL_ERROR", json.readTree(res.body()).get("code").asString());
    }
}
