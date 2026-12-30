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
    record Origins(URI certification, URI legacy, URI catalog) {
        Origins {
            validate(certification);
            if (catalog != null && !catalog.toString().isEmpty()) validate(catalog);
            else catalog = null;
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
    RouteLocator upstreams(RouteLocatorBuilder builder, Origins origins,
            @org.springframework.beans.factory.annotation.Value("${cw.edge.certification-catalog:false}") boolean certificationCatalog) {
        var routes = builder.routes()
                .route("certification-health", r -> r.predicate(ex -> read(ex, Set.of("/api/health")))
                        .uri(origins.certification()));
        if (certificationCatalog) {
            routes.route("certification-types", r -> r.predicate(ex -> ex.getRequest().getMethod() == HttpMethod.GET
                    && ex.getRequest().getURI().getRawPath().matches("/api/public/certification-types(?:/[A-Za-z0-9_-]{1,64})?"))
                    .uri(origins.certification()));
        }
        if (origins.catalog() != null) {
            routes.route("java-catalog", r -> r.predicate(EdgeRoutes::catalogRead).uri(origins.catalog()));
        } else if (origins.legacy() != null) {
            routes.route("legacy-public", r -> r.predicate(ex -> read(ex, PUBLIC_READS))
                    .uri(origins.legacy()));
        }
        return routes.build();
    }

    private static boolean read(ServerWebExchange exchange, Set<String> paths) {
        var request = exchange.getRequest();
        return request.getMethod() == HttpMethod.GET && paths.contains(request.getURI().getRawPath());
    }

    private static final Set<String> CATALOG_LISTS = Set.of("services", "partners", "industries",
            "home", "events", "capability-profile", "methodology", "about", "resources", "assessment-questions", "blogs", "projects");
    private static final Set<String> CATALOG_DETAILS = Set.of("services", "industries", "legal", "blogs", "projects");

    static boolean allowedCatalogPath(String path) {
        if (!path.startsWith("/api/public/")) return false;
        String[] parts = path.substring("/api/public/".length()).split("/", -1);
        if (parts.length == 1) return CATALOG_LISTS.contains(parts[0]);
        return parts.length == 2 && CATALOG_DETAILS.contains(parts[0])
                && parts[1].matches("[A-Za-z0-9_-]{1,160}");
    }

    private static boolean catalogRead(ServerWebExchange exchange) {
        var request = exchange.getRequest();
        return request.getMethod() == HttpMethod.GET && allowedCatalogPath(request.getURI().getRawPath());
    }

}
