package com.climatewallah.gateway;

import java.net.URI;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.web.server.ServerWebExchange;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EdgeRoutes.Origins.class)
class EdgeRoutes {
    private static final Set<String> PUBLIC_READS = Set.of("/api/public/services", "/api/public/about");

    @ConfigurationProperties("cw.edge")
    record Origins(URI certification, URI legacy) {
        Origins {
            validate(certification);
            if (legacy != null && !legacy.toString().isEmpty()) {
                validate(legacy);
            } else {
                legacy = null;
            }
        }

        private static void validate(URI origin) {
            if (origin == null || origin.getHost() == null ||
                    !("http".equals(origin.getScheme()) || "https".equals(origin.getScheme())) ||
                    origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null ||
                    !Set.of("", "/").contains(origin.getPath()) || origin.getPort() == 0 || origin.getPort() > 65535) {
                throw new IllegalArgumentException("Expected an HTTP(S) origin without credentials or path");
            }
        }
    }

    @Bean
    RouteLocator upstreams(RouteLocatorBuilder builder, Origins origins) {
        var routes = builder.routes()
                .route("certification-health", r -> r.predicate(ex -> read(ex, Set.of("/api/health")))
                        .uri(origins.certification()));
        if (origins.legacy() != null) {
            routes.route("legacy-public", r -> r.predicate(ex -> read(ex, PUBLIC_READS))
                    .uri(origins.legacy()));
        }
        return routes.build();
    }

    private static boolean read(ServerWebExchange exchange, Set<String> paths) {
        var request = exchange.getRequest();
        return request.getMethod() == HttpMethod.GET && paths.contains(request.getURI().getRawPath());
    }
}
