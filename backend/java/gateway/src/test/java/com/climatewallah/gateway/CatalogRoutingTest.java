package com.climatewallah.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogRoutingTest {
    private static HttpServer catalog;
    @LocalServerPort int port;

    @DynamicPropertySource static void origins(DynamicPropertyRegistry props) throws IOException {
        catalog = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        catalog.createContext("/", ex -> {
            try (ex) {
                byte[] body = ex.getRequestURI().toString().getBytes();
                ex.sendResponseHeaders(ex.getRequestHeaders().containsKey("Cookie") ? 403 : 200,body.length);
                ex.getResponseBody().write(body);
            }
        });
        catalog.start();
        props.add("cw.edge.catalog", () -> "http://127.0.0.1:"+catalog.getAddress().getPort());
        props.add("cw.edge.certification-catalog", () -> "true");
        props.add("cw.edge.certification", () -> "http://127.0.0.1:"+catalog.getAddress().getPort());
        props.add("cw.edge.legacy", () -> "http://127.0.0.1:1");
    }

    @AfterAll static void stop() { catalog.stop(0); }

    @Test void catalogTakesPrecedenceAndLeavesIdentityPrivate() throws Exception {
        var client = HttpClient.newHttpClient();
        for (String path : new String[]{"/api/public/projects?featured=true", "/api/public/services",
                "/api/public/blogs/green-1","/api/public/home","/api/public/events",
                "/api/public/certification-types","/api/public/certification-types/IGBC","/api/public/settings","/api/admin/auth/me"}) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                    .header("Cookie","private=value").timeout(Duration.ofSeconds(8)).GET().build();
            var result = client.send(request,HttpResponse.BodyHandlers.ofString());
            if (path.endsWith("settings") || path.endsWith("/me")) assertEquals(404,result.statusCode());
            else {
                assertEquals(200,result.statusCode());
                assertEquals(path,result.body());
            }
        }
    }
}
