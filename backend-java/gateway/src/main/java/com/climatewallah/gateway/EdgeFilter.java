package com.climatewallah.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Component
final class EdgeFilter implements WebFilter {
    private static final Logger LOG = LoggerFactory.getLogger(EdgeFilter.class);
    private static final String ID = "X-Request-Id";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String candidate = exchange.getRequest().getHeaders().getFirst(ID);
        String id = candidate != null && SAFE.matcher(candidate).matches()
                ? candidate : UUID.randomUUID().toString();
        var response = exchange.getResponse();
        response.beforeCommit(() -> {
            response.getHeaders().set(ID, id);
            response.getHeaders().remove("Set-Cookie");
            response.getCookies().clear();
            return Mono.empty();
        });

        // Only anonymous reads are registered. Never relay browser credentials or claimed roles.
        var original = exchange.getRequest();
        var request = original.mutate().headers(headers -> {
            headers.clear();
            headers.set("Accept", "application/json");
            headers.set(ID, id);
        }).build();
        return chain.filter(exchange.mutate().request(request).build())
                .onErrorResume(error -> {
                    if (response.isCommitted()) {
                        return Mono.error(error);
                    }
                    HttpStatus status = statusOf(error);
                    if (status.is5xxServerError()) {
                        LOG.warn("Gateway failure request={} status={} type={}", id, status.value(),
                                error.getClass().getSimpleName());
                    }
                    response.setStatusCode(status);
                    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    String problem = """
                            {"code":"%s","message":"%s","traceId":"%s","fields":{},"detail":"%s","request_id":"%s"}
                            """.formatted(status.name(), status.getReasonPhrase(), id,
                            status.is5xxServerError() ? "Service unavailable. Please retry shortly."
                                    : status.getReasonPhrase(), id);
                    var bytes = problem.getBytes(StandardCharsets.UTF_8);
                    response.getHeaders().setContentLength(bytes.length);
                    return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
                });
    }

    private static HttpStatus statusOf(Throwable failure) {
        if (failure instanceof ResponseStatusException ex) {
            HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
            if (status != null) {
                return status;
            }
        }
        if (failure instanceof TimeoutException) {
            return HttpStatus.GATEWAY_TIMEOUT;
        }
        return failure instanceof IOException ? HttpStatus.BAD_GATEWAY : HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
